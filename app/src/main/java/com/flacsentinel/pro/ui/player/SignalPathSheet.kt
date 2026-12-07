package com.flacsentinel.pro.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.PlaybackTelemetry
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.core.model.UsbDacInfo
import com.flacsentinel.pro.ui.components.HairlineDivider
import com.flacsentinel.pro.ui.components.LiquidGlassCard
import com.flacsentinel.pro.ui.components.TelemetryBadge
import com.flacsentinel.pro.ui.components.formatAuditCodecDisplay
import com.flacsentinel.pro.ui.components.formatDetectedCutoffSummary
import com.flacsentinel.pro.ui.components.formatSampleRateKhz
import com.flacsentinel.pro.ui.components.formatSignedDb
import com.flacsentinel.pro.ui.components.formatVerdictInspectorLabel
import com.flacsentinel.pro.ui.theme.SentinelColors
import com.flacsentinel.pro.ui.theme.SentinelTheme
import com.flacsentinel.pro.ui.theme.displayLabel
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignalPathModalSheet(
    telemetry: PlaybackTelemetry,
    currentTrack: TrackUiModel?,
    attachedDac: UsbDacInfo?,
    onRequestUsbPermission: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isBitPerfect = telemetry.dspBypassed && telemetry.lufsNormalizeGainDb == 0f
    val headerAccent = when {
        isBitPerfect && telemetry.dacLocked -> SentinelColors.BitPerfectEmerald
        isBitPerfect -> SentinelColors.VerifiedCyan
        else -> SentinelColors.WarningAmber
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SIGNAL PATH DIAGNOSTIC",
                        style = SentinelTheme.telemetry.badge,
                        color = headerAccent
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (isBitPerfect) "Bit-Perfect Lossless Pipeline" else "LUFS Normalized Pipeline",
                        style = MaterialTheme.typography.titleLarge,
                        color = SentinelColors.TextPrimary
                    )
                }
                TelemetryBadge(
                    label = if (telemetry.dacLocked) "DAC LOCKED" else "SHARED CLOCK",
                    accentColor = if (telemetry.dacLocked) SentinelColors.BitPerfectEmerald else SentinelColors.WarningAmber
                )
            }

            HairlineDivider()

            val bitDepth = currentTrack?.bitDepth?.takeIf { it > 0 } ?: telemetry.bitDepth
            val sampleRate = currentTrack?.sampleRate?.takeIf { it > 0 } ?: telemetry.sampleRate
            val bitrateKbps = currentTrack?.bitrateKbps?.takeIf { it > 0 } ?: telemetry.bitrateKbps
            val drScore = currentTrack?.drScore ?: 0
            val rateStr = formatSampleRateKhz(sampleRate)
            val sourceCodec = currentTrack?.codec?.ifBlank {
                detectSourceCodecLabel(currentTrack.fileName, currentTrack.documentUri)
            } ?: detectSourceCodecLabel(null, null)
            val codecDisplay = formatAuditCodecDisplay(sourceCodec, currentTrack?.fileName, currentTrack?.documentUri)
            val isUncompressedPcm = (sourceCodec == "WAV" || sourceCodec == "AIFF")
            val isAlac = (sourceCodec == "ALAC")
            val isLossyAac = (sourceCodec == "AAC")
            val trackVerdict = currentTrack?.verdict ?: AuditVerdict.VERIFIED_LOSSLESS
            val trackVerdictLabel = formatVerdictInspectorLabel(trackVerdict)
            val trackVerdictColor = when (trackVerdict) {
                AuditVerdict.VERIFIED_LOSSLESS,
                AuditVerdict.UNTAGGED -> SentinelColors.BitPerfectEmerald
                AuditVerdict.FAKE_HIRES_UPSAMPLE,
                AuditVerdict.LOSSY_TRANSCODE_SUSPECT -> SentinelColors.WarningAmber
                AuditVerdict.MD5_MISMATCH,
                AuditVerdict.CRC_ERROR,
                AuditVerdict.BROKEN_CUE -> SentinelColors.AlertCrimson
                AuditVerdict.PENDING -> SentinelColors.VerifiedCyan
            }

            // Stage 1: Source
            SignalStageNode(
                stageNumber = "1",
                title = "Source",
                primaryText = "$codecDisplay ($bitDepth-bit / $rateStr / $bitrateKbps kbps / ${if (drScore > 0) "DR$drScore" else "DR--"})",
                secondaryText = buildString {
                    append(currentTrack?.title ?: "Active Lossless Stream")
                    if (currentTrack != null) {
                        append(" · Cutoff: ${formatDetectedCutoffSummary(currentTrack)}")
                    }
                    if (currentTrack?.isCueVirtualTrack == true) append(" · CUE Virtual Track")
                    if (!currentTrack?.streaminfoMd5.isNullOrBlank()) {
                        append(" · MD5 ${currentTrack?.streaminfoMd5?.take(12)}…")
                    }
                },
                statusBadge = trackVerdictLabel,
                accentColor = trackVerdictColor,
                icon = Icons.Rounded.Album,
                showConnectorBelow = true
            )

            // Stage 2: Decoder
            val md5Verified = telemetry.sourceMd5Verified || (currentTrack?.md5Match == true)
            SignalStageNode(
                stageNumber = "2",
                title = "Decoder",
                primaryText = when {
                    isUncompressedPcm -> "Zero-Copy Native PCM (${telemetry.channels}ch · ${bitDepth}-bit $sourceCodec)"
                    isAlac -> "Android MediaCodec ALAC Native PCM (${telemetry.channels}ch · ${bitDepth}-bit)"
                    isLossyAac -> "Android MediaCodec AAC Decoder (${telemetry.channels}ch)"
                    else -> "libFLAC Native PCM (${telemetry.channels}ch · ${bitDepth}-bit Integer)"
                },
                secondaryText = when {
                    isUncompressedPcm -> "Direct chunked $sourceCodec PCM stream (no compression / no MD5 chunk)"
                    isAlac -> "stsd -> alac lossless stream decoded bit-exact via MediaExtractor + MediaCodec"
                    isLossyAac -> "Lossy MP4/M4A AAC audio stream"
                    md5Verified -> "PCM frame CRC & STREAMINFO MD5 checksum verified"
                    else -> "Audio frames decoded; STREAMINFO MD5 unverified or mismatched"
                },
                statusBadge = when {
                    isUncompressedPcm -> "PCM Native"
                    isAlac -> "ALAC Lossless"
                    isLossyAac -> "Lossy AAC"
                    md5Verified -> "MD5 Verified"
                    else -> "MD5 Warning"
                },
                accentColor = if (isUncompressedPcm || isAlac || md5Verified) SentinelColors.BitPerfectEmerald else SentinelColors.AlertCrimson,
                icon = Icons.Rounded.Memory,
                showConnectorBelow = true
            )

            // Stage 3: DSP / Resampler
            val dspBypassed = telemetry.dspBypassed && telemetry.lufsNormalizeGainDb == 0f
            SignalStageNode(
                stageNumber = "3",
                title = "DSP / Resampler",
                primaryText = if (dspBypassed) {
                    "BYPASSED (Zero Gain / Zero SRC)"
                } else if (telemetry.lufsNormalizeGainDb != 0f) {
                    "LUFS Match (${formatSignedDb(telemetry.lufsNormalizeGainDb)})"
                } else {
                    "Active Gain Staging (Zero SRC)"
                },
                secondaryText = if (dspBypassed) {
                    "Android AudioMixer & sample rate conversion completely bypassed"
                } else {
                    "64-bit floating-point volume match for A/B loudness alignment"
                },
                statusBadge = if (dspBypassed) "BYPASSED" else "LUFS MATCH",
                accentColor = if (dspBypassed) SentinelColors.BitPerfectEmerald else SentinelColors.WarningAmber,
                icon = Icons.Rounded.Tune,
                showConnectorBelow = true
            )

            // Stage 4: Output Sink
            val oboeFmtName = when (telemetry.oboeFormatCode) {
                1 -> "PCM 16-BIT"
                2 -> "PCM 24-BIT"
                3 -> "PCM 32-BIT"
                4 -> "PCM FLOAT32"
                else -> "IDLE"
            }
            val sharingText = when {
                telemetry.oboeExclusive -> "EXCLUSIVE"
                telemetry.halMixerBitPerfect -> "HAL BIT-PERFECT"
                telemetry.oboeSampleRate > 0 -> "SHARED MIXER"
                else -> "STANDBY"
            }
            val actualHwRate = telemetry.oboeSampleRate.takeIf { it > 0 } ?: telemetry.sampleRate
            SignalStageNode(
                stageNumber = "4",
                title = "Output Sink",
                primaryText = "${telemetry.dacName} • $sharingText $oboeFmtName @ ${formatSampleRateKhz(actualHwRate)}",
                secondaryText = buildString {
                    append("Burst: ${telemetry.oboeFramesPerBurst} frames · Ring: ${String.format(Locale.US, "%.0f%%", telemetry.bufferHealthPct.coerceIn(0f, 100f))}")
                    if (telemetry.halActiveMixerSummary.isNotBlank()) {
                        append(" · ${telemetry.halActiveMixerSummary}")
                    }
                },
                statusBadge = sharingText,
                accentColor = if (telemetry.oboeExclusive || telemetry.halMixerBitPerfect) {
                    SentinelColors.BitPerfectEmerald
                } else {
                    SentinelColors.WarningAmber
                },
                icon = Icons.Rounded.Speaker,
                showConnectorBelow = false,
                extraContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "BUFFER HEALTH",
                                style = SentinelTheme.telemetry.micro,
                                color = SentinelColors.TextTertiary
                            )
                            Text(
                                text = String.format(Locale.US, "%.1f%%", telemetry.bufferHealthPct.coerceIn(0f, 100f)),
                                style = SentinelTheme.telemetry.badge,
                                color = SentinelColors.VerifiedCyan
                            )
                        }
                        LinearProgressIndicator(
                            progress = { (telemetry.bufferHealthPct / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(CircleShape),
                            color = if (telemetry.bufferHealthPct >= 30f) SentinelColors.BitPerfectEmerald else SentinelColors.AlertCrimson,
                            trackColor = SentinelColors.GlassBorderSubtle
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (telemetry.dacLocked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                                contentDescription = null,
                                tint = if (telemetry.dacLocked) SentinelColors.BitPerfectEmerald else SentinelColors.WarningAmber,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (telemetry.dacLocked) {
                                    "Exclusive DAC Hardware Lock Active"
                                } else {
                                    "DAC Lock Inactive (OS Mixer / Standby)"
                                },
                                style = SentinelTheme.telemetry.micro,
                                color = if (telemetry.dacLocked) SentinelColors.BitPerfectEmerald else SentinelColors.WarningAmber
                            )
                        }
                    }
                }
            )

            // Attached USB DAC Hardware Info
            if (attachedDac != null) {
                LiquidGlassCard(
                    borderColor = SentinelColors.VerifiedCyan.copy(alpha = 0.35f),
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Usb,
                                    contentDescription = null,
                                    tint = SentinelColors.VerifiedCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = attachedDac.productName.ifBlank { "USB Audio DAC" },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = SentinelColors.TextPrimary
                                )
                            }
                            TelemetryBadge(
                                label = when {
                                    attachedDac.hasPermission && attachedDac.isExclusiveClaimed -> "USB DAC EXCLUSIVE"
                                    attachedDac.permissionDenied -> "PERMISSION DENIED"
                                    !attachedDac.hasPermission -> "PERMISSION REQUIRED"
                                    else -> "INTERNAL / OS MIXER"
                                },
                                accentColor = if (attachedDac.hasPermission && attachedDac.isExclusiveClaimed) {
                                    SentinelColors.BitPerfectEmerald
                                } else {
                                    SentinelColors.WarningAmber
                                }
                            )
                        }

                        Text(
                            text = String.format(
                                Locale.US,
                                "Device ID: %d · USB FD: %s · %s",
                                attachedDac.deviceId,
                                if (attachedDac.usbFileDescriptor >= 0) attachedDac.usbFileDescriptor.toString() else "Pending",
                                if (attachedDac.isUac2) "UAC2" else "UAC1"
                            ),
                            style = SentinelTheme.telemetry.micro,
                            color = SentinelColors.TextSecondary
                        )

                        if (attachedDac.supportedSampleRates.isNotEmpty()) {
                            Text(
                                text = "Rates: ${attachedDac.supportedSampleRates.joinToString(", ") { formatSampleRateKhz(it) }}",
                                style = SentinelTheme.telemetry.micro,
                                color = SentinelColors.TextTertiary
                            )
                        }

                        Button(
                            onClick = onRequestUsbPermission,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (attachedDac.hasPermission) SentinelColors.VerifiedCyan else SentinelColors.BitPerfectEmerald,
                                contentColor = SentinelColors.OledBlack
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (attachedDac.hasPermission) "Re-Sync Exclusive USB DAC & HAL" else "Request Exclusive USB DAC Permission",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

@Composable
private fun SignalStageNode(
    stageNumber: String,
    title: String,
    primaryText: String,
    secondaryText: String,
    statusBadge: String,
    accentColor: Color,
    icon: ImageVector,
    showConnectorBelow: Boolean,
    extraContent: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(28.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.16f))
                    .border(1.dp, accentColor.copy(alpha = 0.65f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stageNumber,
                    style = SentinelTheme.telemetry.badge,
                    color = accentColor
                )
            }
            if (showConnectorBelow) {
                Box(
                    modifier = Modifier
                        .width(1.5.dp)
                        .fillMaxHeight()
                        .background(SentinelColors.GlassBorderHairline)
                )
            }
        }

        LiquidGlassCard(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (showConnectorBelow) 4.dp else 0.dp),
            borderColor = accentColor.copy(alpha = 0.35f),
            contentPadding = PaddingValues(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = title.uppercase(),
                            style = SentinelTheme.telemetry.badge,
                            color = SentinelColors.TextSecondary
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (accentColor == SentinelColors.AlertCrimson) {
                                Icons.Rounded.Warning
                            } else {
                                Icons.Rounded.CheckCircle
                            },
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(13.dp)
                        )
                        TelemetryBadge(label = statusBadge, accentColor = accentColor)
                    }
                }

                Text(
                    text = primaryText,
                    style = MaterialTheme.typography.titleSmall,
                    color = SentinelColors.TextPrimary
                )
                Text(
                    text = secondaryText,
                    style = SentinelTheme.telemetry.micro,
                    color = SentinelColors.TextSecondary
                )
                extraContent?.invoke()
            }
        }
    }
}
