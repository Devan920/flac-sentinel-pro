package com.flacsentinel.pro.ui.spectrogram

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.ColormapType
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.ui.components.HairlineDivider
import com.flacsentinel.pro.ui.components.LiquidGlassCard
import com.flacsentinel.pro.ui.components.LiquidGlassPill
import com.flacsentinel.pro.ui.components.TelemetryBadge
import com.flacsentinel.pro.ui.components.formatAuditCodecDisplay
import com.flacsentinel.pro.ui.components.formatDetectedCutoffSummary
import com.flacsentinel.pro.ui.components.formatDurationMs
import com.flacsentinel.pro.ui.components.formatFrequencyHz
import com.flacsentinel.pro.ui.components.formatShortSpec
import com.flacsentinel.pro.ui.components.formatSignedDb
import com.flacsentinel.pro.ui.components.formatTimePreciseMs
import com.flacsentinel.pro.ui.components.formatVerdictInspectorLabel
import com.flacsentinel.pro.ui.theme.SentinelColors
import com.flacsentinel.pro.ui.theme.SentinelTheme
import com.flacsentinel.pro.ui.theme.accentColor
import com.flacsentinel.pro.ui.theme.shortLabel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private data class FreqTickMark(
    val hz: Float,
    val label: String,
    val isCutoffGuide: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpectrogramScreen(
    viewModel: SpectrogramViewModel,
    bottomInsetPadding: Dp,
    onSelectTrackForSlot: (isSlotB: Boolean, track: TrackUiModel) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val libraryTracks by viewModel.availableTracks.collectAsStateWithLifecycle()

    // 120 Hz Canvas viewport state (mutable FloatStates read directly inside Canvas DrawScope)
    var zoomX by remember { mutableFloatStateOf(1f) }
    var zoomY by remember { mutableFloatStateOf(1f) }
    var viewTimeStart by remember { mutableFloatStateOf(0f) }   // 0..1-1/zoomX
    var viewFreqBottom by remember { mutableFloatStateOf(0f) }  // 0..1-1/zoomY

    var wipeRatio by remember { mutableFloatStateOf(0.5f) }
    var panToolEnabled by remember { mutableStateOf(false) }

    var crosshairNormX by remember { mutableFloatStateOf(0.5f) }
    var crosshairNormYBottom by remember { mutableFloatStateOf(0.45f) }
    var crosshairActive by remember { mutableStateOf(true) }

    var trackPickerSlotIsB by remember { mutableStateOf<Boolean?>(null) }

    val activeSingleSlot = if (state.activeSingleIsB && state.slotB.track != null) state.slotB else state.slotA
    val isAbSplit = state.compareMode != SpectrogramCompareMode.SINGLE &&
        state.slotA.imageBitmap != null && state.slotB.imageBitmap != null

    val displayNyquistHz = remember(state.compareMode, state.slotA.nyquistHz, state.slotB.nyquistHz, activeSingleSlot.nyquistHz) {
        if (state.compareMode != SpectrogramCompareMode.SINGLE &&
            state.slotA.imageBitmap != null && state.slotB.imageBitmap != null
        ) {
            maxOf(state.slotA.nyquistHz, state.slotB.nyquistHz).coerceAtLeast(1000f)
        } else {
            activeSingleSlot.nyquistHz.coerceAtLeast(1000f)
        }
    }

    val crosshairReadout = remember(
        crosshairNormX,
        crosshairNormYBottom,
        displayNyquistHz,
        state.slotA.imageBitmap,
        state.slotB.imageBitmap,
        state.colormap,
        state.dbFloor
    ) {
        if (!crosshairActive) null
        else viewModel.sampleCrosshair(crosshairNormX, crosshairNormYBottom, displayNyquistHz)
    }

    fun resetViewport() {
        zoomX = 1f
        zoomY = 1f
        viewTimeStart = 0f
        viewFreqBottom = 0f
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = bottomInsetPadding + 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SpectrogramHeaderCard(
            state = state,
            onPickTrackA = { trackPickerSlotIsB = false },
            onPickTrackB = { trackPickerSlotIsB = true },
            onSetCompareMode = viewModel::setCompareMode,
            onSetSingleSlot = viewModel::setActiveSingleSlot
        )

        activeSingleSlot.track?.let { inspectedTrack ->
            SpectrogramAuditTelemetryBar(track = inspectedTrack)
        }

        // Crosshair Telemetry Strip
        CrosshairTelemetryStrip(
            readout = crosshairReadout,
            compareMode = state.compareMode,
            activeSingleIsB = state.activeSingleIsB,
            zoomX = zoomX,
            zoomY = zoomY,
            onResetZoom = ::resetViewport
        )

        // Main 120 Hz Zero-Copy Spectrogram Canvas + Axis Rulers
        LiquidGlassCard(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(16.dp),
            contentPadding = PaddingValues(8.dp)
        ) {
            val activeHasContent = activeSingleSlot.imageBitmap != null ||
                state.slotA.imageBitmap != null || state.slotB.imageBitmap != null

            if (!activeHasContent && !state.slotA.isLoading && !state.slotB.isLoading) {
                SpectrogramEmptyPlaceholder(
                    onPickTrack = { trackPickerSlotIsB = false }
                )
            } else {
                SpectrogramCanvasViewport(
                    state = state,
                    displayNyquistHz = displayNyquistHz,
                    zoomX = zoomX,
                    zoomY = zoomY,
                    viewTimeStart = viewTimeStart,
                    viewFreqBottom = viewFreqBottom,
                    wipeRatio = wipeRatio,
                    panToolEnabled = panToolEnabled,
                    crosshairActive = crosshairActive,
                    crosshairNormX = crosshairNormX,
                    crosshairNormYBottom = crosshairNormYBottom,
                    onUpdateViewport = { nx, ny, tx, fy ->
                        zoomX = nx
                        zoomY = ny
                        viewTimeStart = tx
                        viewFreqBottom = fy
                    },
                    onUpdateWipe = { wipeRatio = it },
                    onUpdateCrosshair = { nx, ny ->
                        crosshairActive = true
                        crosshairNormX = nx
                        crosshairNormYBottom = ny
                    }
                )
            }

            if (state.slotA.isLoading || state.slotB.isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(SentinelColors.OledBlack.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            color = SentinelColors.VerifiedCyan,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(30.dp)
                        )
                        Text(
                            text = "Mapping DirectByteBuffer...",
                            style = SentinelTheme.telemetry.badge,
                            color = SentinelColors.VerifiedCyan
                        )
                    }
                }
            }
        }

        // Wipe Slider Bar when in WIPE mode
        if (state.compareMode == SpectrogramCompareMode.WIPE && isAbSplit) {
            LiquidGlassCard(
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TelemetryBadge(label = "A", accentColor = SentinelColors.VerifiedCyan)
                    Slider(
                        value = wipeRatio,
                        onValueChange = { wipeRatio = it.coerceIn(0.02f, 0.98f) },
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = SentinelColors.TextPrimary,
                            activeTrackColor = SentinelColors.VerifiedCyan,
                            inactiveTrackColor = SentinelColors.BitPerfectEmerald.copy(alpha = 0.45f)
                        )
                    )
                    TelemetryBadge(label = "B", accentColor = SentinelColors.BitPerfectEmerald)
                }
            }
        }

        // Bottom Scientific Colormap & Tool Controls
        SpectrogramControlsBar(
            state = state,
            panToolEnabled = panToolEnabled,
            hasZoom = zoomX > 1.01f || zoomY > 1.01f,
            onTogglePanTool = { panToolEnabled = !panToolEnabled },
            onResetZoom = ::resetViewport,
            onSetColormap = viewModel::setColormap,
            onSetZoomAxisMode = viewModel::setZoomAxisMode,
            onToggleHighRes = viewModel::toggleHighResolution,
            onToggleCutoffGuides = viewModel::toggleCutoffGuides,
            onCycleDbFloor = {
                val nextFloor = when {
                    state.dbFloor <= -115f -> -96f
                    state.dbFloor <= -90f -> -72f
                    else -> -120f
                }
                viewModel.setDbFloor(nextFloor)
            }
        )
    }

    if (trackPickerSlotIsB != null) {
        val isB = trackPickerSlotIsB == true
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { trackPickerSlotIsB = null },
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
                Text(
                    text = if (isB) "Select Track B for Visual A/B" else "Select Track A for Spectrogram",
                    style = MaterialTheme.typography.titleMedium,
                    color = SentinelColors.TextPrimary
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(
                        items = libraryTracks,
                        key = { it.documentUri },
                        contentType = { "track_item" }
                    ) { track ->
                        LiquidGlassCard(
                            contentPadding = PaddingValues(11.dp),
                            onClick = {
                                onSelectTrackForSlot(isB, track)
                                if (isB) {
                                    viewModel.loadTrackB(track)
                                } else {
                                    viewModel.loadTrackA(track)
                                }
                                trackPickerSlotIsB = null
                            }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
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
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                TelemetryBadge(
                                    label = formatShortSpec(track.bitDepth, track.sampleRate),
                                    accentColor = track.verdict.accentColor()
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun SpectrogramHeaderCard(
    state: SpectrogramUiState,
    onPickTrackA: () -> Unit,
    onPickTrackB: () -> Unit,
    onSetCompareMode: (SpectrogramCompareMode) -> Unit,
    onSetSingleSlot: (Boolean) -> Unit
) {
    LiquidGlassCard(contentPadding = PaddingValues(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SlotHeaderChip(
                    slotTag = "A",
                    track = state.slotA.track,
                    accent = SentinelColors.VerifiedCyan,
                    active = state.compareMode != SpectrogramCompareMode.SINGLE || !state.activeSingleIsB,
                    onClick = onPickTrackA,
                    modifier = Modifier.weight(1f)
                )
                SlotHeaderChip(
                    slotTag = "B",
                    track = state.slotB.track,
                    accent = SentinelColors.BitPerfectEmerald,
                    active = state.compareMode != SpectrogramCompareMode.SINGLE || state.activeSingleIsB,
                    onClick = onPickTrackB,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SpectrogramCompareMode.entries.forEach { mode ->
                    val enabled = mode == SpectrogramCompareMode.SINGLE ||
                        (state.slotA.track != null && state.slotB.track != null)
                    val icon = when (mode) {
                        SpectrogramCompareMode.SINGLE -> Icons.Rounded.GraphicEq
                        SpectrogramCompareMode.SIDE_BY_SIDE -> Icons.Rounded.ViewColumn
                        SpectrogramCompareMode.WIPE -> Icons.AutoMirrored.Rounded.CompareArrows
                    }
                    LiquidGlassPill(
                        text = mode.label,
                        icon = icon,
                        accentColor = if (enabled) SentinelColors.VerifiedCyan else SentinelColors.TextTertiary,
                        selected = state.compareMode == mode,
                        onClick = {
                            if (enabled) onSetCompareMode(mode)
                            else onPickTrackB()
                        }
                    )
                }

                if (state.compareMode == SpectrogramCompareMode.SINGLE &&
                    state.slotA.track != null && state.slotB.track != null
                ) {
                    LiquidGlassPill(
                        text = if (state.activeSingleIsB) "Viewing B" else "Viewing A",
                        icon = Icons.Rounded.SwapHoriz,
                        accentColor = if (state.activeSingleIsB) {
                            SentinelColors.BitPerfectEmerald
                        } else {
                            SentinelColors.VerifiedCyan
                        },
                        selected = true,
                        onClick = { onSetSingleSlot(!state.activeSingleIsB) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SlotHeaderChip(
    slotTag: String,
    track: TrackUiModel?,
    accent: Color,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active && track != null) accent.copy(alpha = 0.11f) else SentinelColors.ObsidianElevated)
            .border(
                1.dp,
                if (active && track != null) accent.copy(alpha = 0.45f) else SentinelColors.GlassBorderSubtle,
                RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        TelemetryBadge(label = slotTag, accentColor = accent)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track?.title ?: "Tap to Load $slotTag",
                style = MaterialTheme.typography.titleSmall,
                color = if (track != null) SentinelColors.TextPrimary else SentinelColors.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (track != null) {
                Text(
                    text = "${formatShortSpec(track.bitDepth, track.sampleRate)} · ${track.verdict.shortLabel()}",
                    style = SentinelTheme.telemetry.micro,
                    color = track.verdict.accentColor(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SpectrogramAuditTelemetryBar(track: TrackUiModel) {
    val verdict = track.verdict
    val verdictColor = when (verdict) {
        AuditVerdict.VERIFIED_LOSSLESS,
        AuditVerdict.UNTAGGED -> Color(0xFF1ED760)
        AuditVerdict.FAKE_HIRES_UPSAMPLE,
        AuditVerdict.LOSSY_TRANSCODE_SUSPECT -> Color(0xFFFFB454)
        AuditVerdict.MD5_MISMATCH,
        AuditVerdict.CRC_ERROR,
        AuditVerdict.BROKEN_CUE -> Color(0xFFFF4D6D)
        AuditVerdict.PENDING -> Color.White.copy(alpha = 0.65f)
    }
    val codecLabel = formatAuditCodecDisplay(track.codec, track.fileName, track.documentUri)
    val cutoffSummary = formatDetectedCutoffSummary(track)
    val verdictText = formatVerdictInspectorLabel(verdict)

    LiquidGlassCard(
        shape = RoundedCornerShape(12.dp),
        borderColor = verdictColor.copy(alpha = 0.35f),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "Codec: $codecLabel • ${formatShortSpec(track.bitDepth, track.sampleRate)}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append("Detected Cutoff: $cutoffSummary")
                        if (track.sampleRate >= 88_200) {
                            append(" • >24k Floor: ${formatSignedDb(track.ultrasonicNoiseFloorDb)}")
                        }
                    },
                    fontSize = 11.sp,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = CircleShape,
                color = verdictColor.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, verdictColor.copy(alpha = 0.45f))
            ) {
                Text(
                    text = verdictText,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = verdictColor,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun CrosshairTelemetryStrip(
    readout: CrosshairReadout?,
    compareMode: SpectrogramCompareMode,
    activeSingleIsB: Boolean,
    zoomX: Float,
    zoomY: Float,
    onResetZoom: () -> Unit
) {
    LiquidGlassCard(
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (readout != null) {
                val timeStr = if (compareMode == SpectrogramCompareMode.SINGLE && activeSingleIsB && readout.timeMsB != null) {
                    formatTimePreciseMs(readout.timeMsB)
                } else {
                    formatTimePreciseMs(readout.timeMsA)
                }
                val freqStr = formatFrequencyHz(readout.freqHz)
                val dbText = when {
                    compareMode != SpectrogramCompareMode.SINGLE && readout.dbFsA != null && readout.dbFsB != null ->
                        String.format(Locale.US, "A:%.1f / B:%.1f dBFS", readout.dbFsA, readout.dbFsB)
                    compareMode == SpectrogramCompareMode.SINGLE && activeSingleIsB && readout.dbFsB != null ->
                        String.format(Locale.US, "%.1f dBFS", readout.dbFsB)
                    readout.dbFsA != null ->
                        String.format(Locale.US, "%.1f dBFS", readout.dbFsA)
                    readout.dbFsB != null ->
                        String.format(Locale.US, "%.1f dBFS", readout.dbFsB)
                    else -> "-- dBFS"
                }

                Text(
                    text = "T $timeStr  ·  F $freqStr  ·  $dbText",
                    style = SentinelTheme.telemetry.badge,
                    color = SentinelColors.VerifiedCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Text(
                    text = "Touch spectrogram to sample Time / Hz / dBFS",
                    style = SentinelTheme.telemetry.micro,
                    color = SentinelColors.TextTertiary,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = String.format(Locale.US, "%.1f× · %.1f×", zoomX, zoomY),
                style = SentinelTheme.telemetry.micro,
                color = if (zoomX > 1.01f || zoomY > 1.01f) SentinelColors.BitPerfectEmerald else SentinelColors.TextSecondary,
                modifier = Modifier.clickable(onClick = onResetZoom)
            )
        }
    }
}

@Composable
private fun SpectrogramCanvasViewport(
    state: SpectrogramUiState,
    displayNyquistHz: Float,
    zoomX: Float,
    zoomY: Float,
    viewTimeStart: Float,
    viewFreqBottom: Float,
    wipeRatio: Float,
    panToolEnabled: Boolean,
    crosshairActive: Boolean,
    crosshairNormX: Float,
    crosshairNormYBottom: Float,
    onUpdateViewport: (zoomX: Float, zoomY: Float, viewTimeStart: Float, viewFreqBottom: Float) -> Unit,
    onUpdateWipe: (Float) -> Unit,
    onUpdateCrosshair: (normX: Float, normYBottom: Float) -> Unit
) {
    val density = LocalDensity.current

    val latestCompareMode by rememberUpdatedState(state.compareMode)
    val latestZoomAxisMode by rememberUpdatedState(state.zoomAxisMode)
    val latestPanTool by rememberUpdatedState(panToolEnabled)
    val latestZoomX by rememberUpdatedState(zoomX)
    val latestZoomY by rememberUpdatedState(zoomY)
    val latestViewTimeStart by rememberUpdatedState(viewTimeStart)
    val latestViewFreqBottom by rememberUpdatedState(viewFreqBottom)
    val latestWipeRatio by rememberUpdatedState(wipeRatio)
    val latestOnUpdateViewport by rememberUpdatedState(onUpdateViewport)
    val latestOnUpdateWipe by rememberUpdatedState(onUpdateWipe)
    val latestOnUpdateCrosshair by rememberUpdatedState(onUpdateCrosshair)

    val spanX = 1f / zoomX
    val spanY = 1f / zoomY
    val viewFreqTop = (viewFreqBottom + spanY).coerceAtMost(1f)

    // Compute visible Y-axis ticks (0 Hz, 16 kHz, 20 kHz, 22.05 kHz, Nyquist)
    val freqTicks = remember(displayNyquistHz, viewFreqBottom, viewFreqTop) {
        buildFrequencyTicks(
            nyquistHz = displayNyquistHz,
            visFreqMinHz = viewFreqBottom * displayNyquistHz,
            visFreqMaxHz = viewFreqTop * displayNyquistHz
        )
    }

    val activeSlot = if (state.activeSingleIsB && state.slotB.track != null) state.slotB else state.slotA
    val refDurationMs = activeSlot.durationMs.takeIf { it > 0L }
        ?: state.slotA.durationMs.takeIf { it > 0L }
        ?: state.slotB.durationMs

    val cutoffGuideEffect = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            // Left Frequency Axis Ruler
            BoxWithConstraints(
                modifier = Modifier
                    .width(50.dp)
                    .fillMaxHeight()
                    .padding(end = 4.dp)
            ) {
                val hDp = maxHeight
                freqTicks.forEach { tick ->
                    val freqNorm = (tick.hz / displayNyquistHz).coerceIn(0f, 1f)
                    val relFromTop = ((viewFreqTop - freqNorm) / spanY).coerceIn(0f, 1f)
                    val yOffset = hDp * relFromTop
                    Text(
                        text = tick.label,
                        style = SentinelTheme.telemetry.micro,
                        color = if (tick.isCutoffGuide) SentinelColors.WarningAmber else SentinelColors.TextSecondary,
                        maxLines = 1,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = (yOffset - 7.dp).coerceIn(0.dp, (hDp - 14.dp).coerceAtLeast(0.dp)))
                    )
                }
            }

            // 120 Hz Zero-Allocation Interactive Spectrogram Canvas
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(8.dp))
                    .background(SentinelColors.OledBlack)
                    .border(1.dp, SentinelColors.GlassBorderSubtle, RoundedCornerShape(8.dp))
                    .pointerInput(Unit) {
                        val wipeHitRadiusPx = with(density) { 26.dp.toPx() }

                        awaitEachGesture {
                            var curZoomX = latestZoomX
                            var curZoomY = latestZoomY
                            var curTimeStart = latestViewTimeStart
                            var curFreqBottom = latestViewFreqBottom
                            var curWipe = latestWipeRatio

                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                            var draggingWipe = latestCompareMode == SpectrogramCompareMode.WIPE &&
                                abs(firstDown.position.x - (curWipe * size.width)) <= wipeHitRadiusPx

                            if (!draggingWipe && !latestPanTool && currentEvent.changes.count { it.pressed } == 1) {
                                val (nx, nyBottom) = mapTouchToNormalized(
                                    pos = firstDown.position,
                                    width = size.width.toFloat(),
                                    height = size.height.toFloat(),
                                    compareMode = latestCompareMode,
                                    viewTimeStart = curTimeStart,
                                    viewFreqBottom = curFreqBottom,
                                    zoomX = curZoomX,
                                    zoomY = curZoomY
                                )
                                latestOnUpdateCrosshair(nx, nyBottom)
                            }

                            while (true) {
                                val event = awaitPointerEvent()
                                val pressedChanges = event.changes.filter { it.pressed }
                                if (pressedChanges.isEmpty()) break

                                if (pressedChanges.size >= 2) {
                                    draggingWipe = false
                                    val p0 = pressedChanges[0]
                                    val p1 = pressedChanges[1]

                                    val prevSpanX = abs(p0.previousPosition.x - p1.previousPosition.x)
                                    val currSpanX = abs(p0.position.x - p1.position.x)
                                    val prevSpanY = abs(p0.previousPosition.y - p1.previousPosition.y)
                                    val currSpanY = abs(p0.position.y - p1.position.y)

                                    val totalZoom = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    val centroid = event.calculateCentroid(useCurrent = true)

                                    val (scaleX, scaleY) = when (latestZoomAxisMode) {
                                        ZoomAxisMode.COUPLED -> totalZoom to totalZoom
                                        ZoomAxisMode.TIME_X -> {
                                            val sx = if (prevSpanX > 24f && currSpanX > 12f) {
                                                (currSpanX / prevSpanX).coerceIn(0.75f, 1.35f)
                                            } else totalZoom
                                            sx to 1f
                                        }
                                        ZoomAxisMode.FREQ_Y -> {
                                            val sy = if (prevSpanY > 24f && currSpanY > 12f) {
                                                (currSpanY / prevSpanY).coerceIn(0.75f, 1.35f)
                                            } else totalZoom
                                            1f to sy
                                        }
                                        ZoomAxisMode.SMART_XY -> {
                                            val sx = if (prevSpanX > 28f && currSpanX > 16f) {
                                                (currSpanX / prevSpanX).coerceIn(0.75f, 1.35f)
                                            } else 1f
                                            val sy = if (prevSpanY > 28f && currSpanY > 16f) {
                                                (currSpanY / prevSpanY).coerceIn(0.75f, 1.35f)
                                            } else 1f
                                            if (sx == 1f && sy == 1f) totalZoom to totalZoom else sx to sy
                                        }
                                    }

                                    val oldSpanX = 1f / curZoomX
                                    val oldSpanY = 1f / curZoomY
                                    val nextZoomX = (curZoomX * scaleX).coerceIn(1f, 32f)
                                    val nextZoomY = (curZoomY * scaleY).coerceIn(1f, 16f)
                                    val nextSpanX = 1f / nextZoomX
                                    val nextSpanY = 1f / nextZoomY

                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                    val h = size.height.toFloat().coerceAtLeast(1f)
                                    val focusX = (centroid.x / w).coerceIn(0f, 1f)
                                    val focusYFromTop = (centroid.y / h).coerceIn(0f, 1f)

                                    val anchorTime = curTimeStart + focusX * oldSpanX
                                    val anchorFreq = (curFreqBottom + oldSpanY) - focusYFromTop * oldSpanY

                                    val panDeltaX = -(pan.x / w) * nextSpanX
                                    val panDeltaY = (pan.y / h) * nextSpanY

                                    curZoomX = nextZoomX
                                    curZoomY = nextZoomY
                                    curTimeStart = (anchorTime - focusX * nextSpanX + panDeltaX)
                                        .coerceIn(0f, (1f - nextSpanX).coerceAtLeast(0f))
                                    curFreqBottom = (anchorFreq - (1f - focusYFromTop) * nextSpanY + panDeltaY)
                                        .coerceIn(0f, (1f - nextSpanY).coerceAtLeast(0f))

                                    latestOnUpdateViewport(curZoomX, curZoomY, curTimeStart, curFreqBottom)
                                    pressedChanges.forEach { it.consume() }
                                } else {
                                    val change = pressedChanges.first()
                                    val delta = change.position - change.previousPosition
                                    if (draggingWipe) {
                                        curWipe = (change.position.x / size.width.toFloat()).coerceIn(0.02f, 0.98f)
                                        latestOnUpdateWipe(curWipe)
                                        change.consume()
                                    } else if (latestPanTool && (curZoomX > 1.01f || curZoomY > 1.01f)) {
                                        val sX = 1f / curZoomX
                                        val sY = 1f / curZoomY
                                        curTimeStart = (curTimeStart - (delta.x / size.width.toFloat()) * sX)
                                            .coerceIn(0f, (1f - sX).coerceAtLeast(0f))
                                        curFreqBottom = (curFreqBottom + (delta.y / size.height.toFloat()) * sY)
                                            .coerceIn(0f, (1f - sY).coerceAtLeast(0f))
                                        latestOnUpdateViewport(curZoomX, curZoomY, curTimeStart, curFreqBottom)
                                        change.consume()
                                    } else {
                                        val (nx, nyBottom) = mapTouchToNormalized(
                                            pos = change.position,
                                            width = size.width.toFloat(),
                                            height = size.height.toFloat(),
                                            compareMode = latestCompareMode,
                                            viewTimeStart = curTimeStart,
                                            viewFreqBottom = curFreqBottom,
                                            zoomX = curZoomX,
                                            zoomY = curZoomY
                                        )
                                        latestOnUpdateCrosshair(nx, nyBottom)
                                        change.consume()
                                    }
                                }
                            }
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height

                    when (state.compareMode) {
                        SpectrogramCompareMode.SINGLE -> {
                            val slot = if (state.activeSingleIsB && state.slotB.imageBitmap != null) state.slotB else state.slotA
                            slot.imageBitmap?.let { bmp ->
                                drawAlignedSpectrogramBitmap(
                                    bitmap = bmp,
                                    slotNyquistHz = slot.nyquistHz,
                                    displayNyquistHz = displayNyquistHz,
                                    viewTimeStart = viewTimeStart,
                                    viewFreqBottom = viewFreqBottom,
                                    zoomX = zoomX,
                                    zoomY = zoomY,
                                    dstLeft = 0f,
                                    dstWidth = w,
                                    dstHeight = h
                                )
                            }
                        }
                        SpectrogramCompareMode.SIDE_BY_SIDE -> {
                            val halfW = w * 0.5f
                            state.slotA.imageBitmap?.let { bmpA ->
                                drawAlignedSpectrogramBitmap(
                                    bitmap = bmpA,
                                    slotNyquistHz = state.slotA.nyquistHz,
                                    displayNyquistHz = displayNyquistHz,
                                    viewTimeStart = viewTimeStart,
                                    viewFreqBottom = viewFreqBottom,
                                    zoomX = zoomX,
                                    zoomY = zoomY,
                                    dstLeft = 0f,
                                    dstWidth = halfW,
                                    dstHeight = h
                                )
                            }
                            state.slotB.imageBitmap?.let { bmpB ->
                                drawAlignedSpectrogramBitmap(
                                    bitmap = bmpB,
                                    slotNyquistHz = state.slotB.nyquistHz,
                                    displayNyquistHz = displayNyquistHz,
                                    viewTimeStart = viewTimeStart,
                                    viewFreqBottom = viewFreqBottom,
                                    zoomX = zoomX,
                                    zoomY = zoomY,
                                    dstLeft = halfW,
                                    dstWidth = halfW,
                                    dstHeight = h
                                )
                            }
                            drawLine(
                                color = SentinelColors.GlassBorderStrong,
                                start = Offset(halfW, 0f),
                                end = Offset(halfW, h),
                                strokeWidth = 2f
                            )
                        }
                        SpectrogramCompareMode.WIPE -> {
                            val wipeX = (wipeRatio * w).coerceIn(1f, w - 1f)
                            state.slotA.imageBitmap?.let { bmpA ->
                                clipRect(left = 0f, top = 0f, right = wipeX, bottom = h) {
                                    drawAlignedSpectrogramBitmap(
                                        bitmap = bmpA,
                                        slotNyquistHz = state.slotA.nyquistHz,
                                        displayNyquistHz = displayNyquistHz,
                                        viewTimeStart = viewTimeStart,
                                        viewFreqBottom = viewFreqBottom,
                                        zoomX = zoomX,
                                        zoomY = zoomY,
                                        dstLeft = 0f,
                                        dstWidth = w,
                                        dstHeight = h
                                    )
                                }
                            }
                            state.slotB.imageBitmap?.let { bmpB ->
                                clipRect(left = wipeX, top = 0f, right = w, bottom = h) {
                                    drawAlignedSpectrogramBitmap(
                                        bitmap = bmpB,
                                        slotNyquistHz = state.slotB.nyquistHz,
                                        displayNyquistHz = displayNyquistHz,
                                        viewTimeStart = viewTimeStart,
                                        viewFreqBottom = viewFreqBottom,
                                        zoomX = zoomX,
                                        zoomY = zoomY,
                                        dstLeft = 0f,
                                        dstWidth = w,
                                        dstHeight = h
                                    )
                                }
                            }
                            // Glowing vertical hairline wipe bar
                            drawLine(
                                color = SentinelColors.VerifiedCyan.copy(alpha = 0.35f),
                                start = Offset(wipeX, 0f),
                                end = Offset(wipeX, h),
                                strokeWidth = 7f
                            )
                            drawLine(
                                color = Color.White,
                                start = Offset(wipeX, 0f),
                                end = Offset(wipeX, h),
                                strokeWidth = 2f
                            )
                            drawCircle(
                                color = SentinelColors.ObsidianElevated,
                                radius = 14f,
                                center = Offset(wipeX, h * 0.5f)
                            )
                            drawCircle(
                                color = SentinelColors.VerifiedCyan,
                                radius = 11f,
                                center = Offset(wipeX, h * 0.5f)
                            )
                        }
                    }

                    // Cutoff reference guides (16 kHz / 20 kHz / 22.05 kHz)
                    if (state.showCutoffGuides) {
                        for (tick in freqTicks) {
                            if (tick.isCutoffGuide) {
                                val freqNorm = tick.hz / displayNyquistHz
                                val y = ((viewFreqTop - freqNorm) / spanY) * h
                                if (y in 2f..(h - 2f)) {
                                    drawLine(
                                        color = SentinelColors.WarningAmber.copy(alpha = 0.42f),
                                        start = Offset(0f, y),
                                        end = Offset(w, y),
                                        strokeWidth = 1.5f,
                                        pathEffect = cutoffGuideEffect
                                    )
                                }
                            }
                        }
                    }

                    // Interactive Crosshair Overlay
                    if (crosshairActive) {
                        val cy = (((viewFreqTop - crosshairNormYBottom) / spanY) * h)
                        val relX = ((crosshairNormX - viewTimeStart) / spanX)
                        if (cy in 0f..h) {
                            drawLine(
                                color = SentinelColors.VerifiedCyan.copy(alpha = 0.55f),
                                start = Offset(0f, cy),
                                end = Offset(w, cy),
                                strokeWidth = 1.5f
                            )
                        }
                        if (state.compareMode == SpectrogramCompareMode.SIDE_BY_SIDE) {
                            val halfW = w * 0.5f
                            if (relX in 0f..1f) {
                                val cxLeft = relX * halfW
                                val cxRight = halfW + relX * halfW
                                drawLine(
                                    color = SentinelColors.VerifiedCyan.copy(alpha = 0.55f),
                                    start = Offset(cxLeft, 0f),
                                    end = Offset(cxLeft, h),
                                    strokeWidth = 1.5f
                                )
                                drawLine(
                                    color = SentinelColors.BitPerfectEmerald.copy(alpha = 0.55f),
                                    start = Offset(cxRight, 0f),
                                    end = Offset(cxRight, h),
                                    strokeWidth = 1.5f
                                )
                                if (cy in 0f..h) {
                                    drawCircle(
                                        color = SentinelColors.VerifiedCyan,
                                        radius = 5f,
                                        center = Offset(cxLeft, cy)
                                    )
                                    drawCircle(
                                        color = SentinelColors.BitPerfectEmerald,
                                        radius = 5f,
                                        center = Offset(cxRight, cy)
                                    )
                                }
                            }
                        } else if (relX in 0f..1f) {
                            val cx = relX * w
                            drawLine(
                                color = SentinelColors.VerifiedCyan.copy(alpha = 0.65f),
                                start = Offset(cx, 0f),
                                end = Offset(cx, h),
                                strokeWidth = 1.5f
                            )
                            if (cy in 0f..h) {
                                drawCircle(
                                    color = Color.White,
                                    radius = 5f,
                                    center = Offset(cx, cy)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom Time Axis Ticks
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 50.dp, top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val tickFractions = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
            tickFractions.forEach { f ->
                val normT = viewTimeStart + f * spanX
                val timeMs = (normT * refDurationMs).toLong()
                Text(
                    text = formatDurationMs(timeMs),
                    style = SentinelTheme.telemetry.micro,
                    color = SentinelColors.TextTertiary
                )
            }
        }
    }
}

private fun DrawScope.drawAlignedSpectrogramBitmap(
    bitmap: ImageBitmap,
    slotNyquistHz: Float,
    displayNyquistHz: Float,
    viewTimeStart: Float,
    viewFreqBottom: Float,
    zoomX: Float,
    zoomY: Float,
    dstLeft: Float,
    dstWidth: Float,
    dstHeight: Float
) {
    val spanY = 1f / zoomY
    val viewFreqTop = viewFreqBottom + spanY
    val freqTopNorm = (slotNyquistHz / displayNyquistHz).coerceIn(0.01f, 1f)

    val fullW = dstWidth * zoomX
    val dstX = dstLeft - viewTimeStart * fullW

    val imgTopY = ((viewFreqTop - freqTopNorm) / spanY) * dstHeight
    val imgBottomY = (viewFreqTop / spanY) * dstHeight
    val imgHeight = imgBottomY - imgTopY

    clipRect(left = dstLeft, top = 0f, right = dstLeft + dstWidth, bottom = dstHeight) {
        drawImage(
            image = bitmap,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(bitmap.width, bitmap.height),
            dstOffset = IntOffset(dstX.roundToInt(), imgTopY.roundToInt()),
            dstSize = IntSize(fullW.roundToInt().coerceAtLeast(1), imgHeight.roundToInt().coerceAtLeast(1)),
            filterQuality = FilterQuality.Medium
        )
    }
}

private fun mapTouchToNormalized(
    pos: Offset,
    width: Float,
    height: Float,
    compareMode: SpectrogramCompareMode,
    viewTimeStart: Float,
    viewFreqBottom: Float,
    zoomX: Float,
    zoomY: Float
): Pair<Float, Float> {
    val safeW = width.coerceAtLeast(1f)
    val safeH = height.coerceAtLeast(1f)
    val relX = if (compareMode == SpectrogramCompareMode.SIDE_BY_SIDE) {
        val halfW = safeW * 0.5f
        val localX = if (pos.x <= halfW) pos.x else pos.x - halfW
        (localX / halfW).coerceIn(0f, 1f)
    } else {
        (pos.x / safeW).coerceIn(0f, 1f)
    }
    val relYFromTop = (pos.y / safeH).coerceIn(0f, 1f)
    val spanX = 1f / zoomX
    val spanY = 1f / zoomY
    val normX = (viewTimeStart + relX * spanX).coerceIn(0f, 1f)
    val normYBottom = ((viewFreqBottom + spanY) - relYFromTop * spanY).coerceIn(0f, 1f)
    return normX to normYBottom
}

private fun buildFrequencyTicks(
    nyquistHz: Float,
    visFreqMinHz: Float,
    visFreqMaxHz: Float
): List<FreqTickMark> {
    val candidates = mutableListOf(
        FreqTickMark(0f, "0 Hz", isCutoffGuide = false),
        FreqTickMark(16_000f, "16 kHz", isCutoffGuide = true),
        FreqTickMark(20_000f, "20 kHz", isCutoffGuide = true),
        FreqTickMark(22_050f, "22.05k", isCutoffGuide = true),
        FreqTickMark(nyquistHz, formatFrequencyHz(nyquistHz).replace(" kHz", "k"), isCutoffGuide = false)
    )
    if (visFreqMaxHz - visFreqMinHz < 12_000f) {
        val step = 2_000f
        var f = (((visFreqMinHz / step).toInt() + 1) * step)
        while (f < visFreqMaxHz) {
            if (candidates.none { abs(it.hz - f) < 900f }) {
                candidates.add(FreqTickMark(f, formatFrequencyHz(f).replace(" kHz", "k"), false))
            }
            f += step
        }
    }
    val visible = candidates
        .filter { it.hz in (visFreqMinHz - 50f)..(visFreqMaxHz + 50f) }
        .sortedBy { it.hz }

    // Deduplicate labels too close in visible percentage
    val spanHz = (visFreqMaxHz - visFreqMinHz).coerceAtLeast(100f)
    val filtered = mutableListOf<FreqTickMark>()
    for (tick in visible) {
        val prev = filtered.lastOrNull()
        if (prev == null || ((tick.hz - prev.hz) / spanHz) > 0.085f || tick.hz == nyquistHz) {
            if (prev != null && tick.hz == nyquistHz && ((tick.hz - prev.hz) / spanHz) <= 0.085f) {
                filtered[filtered.lastIndex] = tick
            } else {
                filtered.add(tick)
            }
        }
    }
    return filtered
}

@Composable
private fun SpectrogramControlsBar(
    state: SpectrogramUiState,
    panToolEnabled: Boolean,
    hasZoom: Boolean,
    onTogglePanTool: () -> Unit,
    onResetZoom: () -> Unit,
    onSetColormap: (ColormapType) -> Unit,
    onSetZoomAxisMode: (ZoomAxisMode) -> Unit,
    onToggleHighRes: () -> Unit,
    onToggleCutoffGuides: () -> Unit,
    onCycleDbFloor: () -> Unit
) {
    LiquidGlassCard(
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ColormapType.entries.forEach { map ->
                    LiquidGlassPill(
                        text = map.name,
                        accentColor = SentinelColors.VerifiedCyan,
                        selected = state.colormap == map,
                        onClick = { onSetColormap(map) }
                    )
                }
                LiquidGlassPill(
                    text = "Floor ${state.dbFloor.toInt()}dB",
                    accentColor = SentinelColors.TextPrimary,
                    selected = false,
                    onClick = onCycleDbFloor
                )
            }

            HairlineDivider()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LiquidGlassPill(
                    text = if (panToolEnabled) "Pan Tool" else "Crosshair",
                    icon = if (panToolEnabled) Icons.Rounded.PanTool else Icons.Rounded.CropFree,
                    accentColor = SentinelColors.BitPerfectEmerald,
                    selected = panToolEnabled,
                    onClick = onTogglePanTool
                )
                if (hasZoom) {
                    LiquidGlassPill(
                        text = "Reset 1×",
                        icon = Icons.Rounded.RestartAlt,
                        accentColor = SentinelColors.WarningAmber,
                        selected = true,
                        onClick = onResetZoom
                    )
                }
                ZoomAxisMode.entries.forEach { axisMode ->
                    LiquidGlassPill(
                        text = axisMode.label,
                        icon = Icons.Rounded.Tune,
                        accentColor = SentinelColors.VerifiedCyan,
                        selected = state.zoomAxisMode == axisMode,
                        onClick = { onSetZoomAxisMode(axisMode) }
                    )
                }
                LiquidGlassPill(
                    text = if (state.highResolution) "1024×512" else "512×256",
                    icon = Icons.Rounded.HighQuality,
                    accentColor = SentinelColors.BitPerfectEmerald,
                    selected = state.highResolution,
                    onClick = onToggleHighRes
                )
                LiquidGlassPill(
                    text = "Cutoff Lines",
                    accentColor = SentinelColors.WarningAmber,
                    selected = state.showCutoffGuides,
                    onClick = onToggleCutoffGuides
                )
            }
        }
    }
}

@Composable
private fun SpectrogramEmptyPlaceholder(
    onPickTrack: () -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(24.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = SentinelColors.VerifiedCyan,
                modifier = Modifier.size(40.dp)
            )
            Text(
                text = "Zero-Copy Spectral Inspector",
                style = MaterialTheme.typography.titleMedium,
                color = SentinelColors.TextPrimary
            )
            Text(
                text = "Select Track A (and optionally Track B) to inspect native C++ DirectByteBuffer spectrograms, ultrasonic roll-off, and A/B wipe cutoffs.",
                style = MaterialTheme.typography.bodySmall,
                color = SentinelColors.TextSecondary
            )
            LiquidGlassPill(
                text = "Load Track A",
                accentColor = SentinelColors.VerifiedCyan,
                selected = true,
                onClick = onPickTrack
            )
        }
    }
}
