package com.flacsentinel.pro.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.ui.components.LiquidAmbientBackdrop
import com.flacsentinel.pro.ui.dashboard.DashboardScreen
import com.flacsentinel.pro.ui.dashboard.DashboardViewModel
import com.flacsentinel.pro.ui.theme.SentinelColors

/**
 * Hosts the power-user Deep Library Audit workbench (batch FFT Fake Hi-Res & MD5 scanner,
 * DR telemetry counters, verdict filters, A/B staging, and JSON/CSV/HTML report exports)
 * launched cleanly from Settings -> Library & Quality Tools.
 */
@Composable
fun DeepAuditDialog(
    dashboardVm: DashboardViewModel,
    currentPlayingTrackId: Long?,
    stagedTrackAId: Long?,
    stagedTrackBId: Long?,
    onInspectSpectrogram: (TrackUiModel) -> Unit,
    onSetTrackA: (TrackUiModel) -> Unit,
    onSetTrackB: (TrackUiModel) -> Unit,
    onOpenAbCompare: () -> Unit,
    onOpenCueForensics: () -> Unit,
    onOpenRemoteLibrary: () -> Unit,
    onOpenBatchTagger: (List<TrackUiModel>) -> Unit,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        LiquidAmbientBackdrop(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Close Deep Audit",
                            tint = SentinelColors.TextPrimary
                        )
                    }
                    Text(
                        text = "Deep Library Audit",
                        style = MaterialTheme.typography.titleLarge,
                        color = SentinelColors.TextPrimary
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    DashboardScreen(
                        viewModel = dashboardVm,
                        currentPlayingTrackId = currentPlayingTrackId,
                        stagedTrackAId = stagedTrackAId,
                        stagedTrackBId = stagedTrackBId,
                        bottomInsetPadding = 16.dp,
                        onInspectSpectrogram = { track ->
                            onDismiss()
                            onInspectSpectrogram(track)
                        },
                        onSetTrackA = onSetTrackA,
                        onSetTrackB = onSetTrackB,
                        onOpenAbCompare = {
                            onDismiss()
                            onOpenAbCompare()
                        },
                        onOpenCueForensics = onOpenCueForensics,
                        onOpenRemoteLibrary = onOpenRemoteLibrary,
                        onOpenBatchTagger = onOpenBatchTagger,
                        onShowMessage = onShowMessage
                    )
                }
            }
        }
    }
}
