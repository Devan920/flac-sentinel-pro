package com.flacsentinel.pro.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.flacsentinel.pro.BuildConfig
import com.flacsentinel.pro.core.model.OtaReleaseInfo
import com.flacsentinel.pro.core.model.OtaUpdateState
import com.flacsentinel.pro.ui.components.HairlineDivider
import com.flacsentinel.pro.ui.components.LiquidGlassCard
import com.flacsentinel.pro.ui.components.TelemetryBadge
import com.flacsentinel.pro.ui.theme.SentinelColors
import com.flacsentinel.pro.ui.theme.SentinelTheme
import java.util.Locale

@Composable
fun OtaUpdateDialog(
    otaState: OtaUpdateState,
    onDownloadAndInstall: (OtaReleaseInfo) -> Unit,
    onTriggerInstall: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val release = when (otaState) {
        is OtaUpdateState.UpdateAvailable -> otaState.release
        is OtaUpdateState.Downloading -> otaState.release
        is OtaUpdateState.ReadyToInstall -> otaState.release
        else -> null
    } ?: return

    val sizeMb = if (release.apkSizeBytes > 0L) {
        String.format(Locale.US, "%.1f MB", release.apkSizeBytes / (1024f * 1024f))
    } else {
        "APK"
    }

    Dialog(onDismissRequest = {
        if (otaState !is OtaUpdateState.Downloading) onDismiss()
    }) {
        LiquidGlassCard(
            modifier = Modifier.fillMaxWidth(),
            borderColor = SentinelColors.BitPerfectEmerald.copy(alpha = 0.45f),
            containerColor = SentinelColors.GlassOverlayDark,
            contentPadding = PaddingValues(18.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = SentinelColors.BitPerfectEmerald,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Update Available",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = SentinelColors.TextPrimary
                        )
                        Text(
                            text = release.releaseTitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = SentinelColors.TextSecondary
                        )
                    }
                    TelemetryBadge(
                        label = "${BuildConfig.VERSION_NAME} → ${release.versionName}",
                        accentColor = SentinelColors.BitPerfectEmerald
                    )
                }

                HairlineDivider()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = release.releaseNotes.ifBlank {
                            "New FLAC Sentinel Pro release (${release.tagName}, $sizeMb) is ready to install."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelColors.TextSecondary
                    )
                }

                when (otaState) {
                    is OtaUpdateState.Downloading -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearProgressIndicator(
                                progress = { (otaState.progressPercent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp),
                                color = SentinelColors.BitPerfectEmerald,
                                trackColor = SentinelColors.GlassBorderSubtle
                            )
                            Text(
                                text = "Downloading update… ${otaState.progressPercent}% ($sizeMb)",
                                style = SentinelTheme.telemetry.micro,
                                color = SentinelColors.VerifiedCyan
                            )
                        }
                    }

                    is OtaUpdateState.ReadyToInstall -> {
                        if (otaState.needsInstallPermission) {
                            Text(
                                text = "Enable \"Install unknown apps\" for FLAC Sentinel Pro in Android Settings, then tap Install APK.",
                                style = MaterialTheme.typography.bodySmall,
                                color = SentinelColors.WarningAmber
                            )
                        } else {
                            Text(
                                text = "Package downloaded cleanly. Ready to launch Android installer.",
                                style = MaterialTheme.typography.bodySmall,
                                color = SentinelColors.BitPerfectEmerald
                            )
                        }
                    }

                    else -> Unit
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (otaState !is OtaUpdateState.Downloading) {
                        TextButton(onClick = onDismiss) {
                            Text("Later", color = SentinelColors.TextSecondary)
                        }
                        Spacer(modifier = Modifier.size(8.dp))
                    }

                    when (otaState) {
                        is OtaUpdateState.UpdateAvailable -> {
                            Button(
                                onClick = { onDownloadAndInstall(release) },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = SentinelColors.BitPerfectEmerald,
                                    contentColor = SentinelColors.OledBlack
                                )
                            ) {
                                Text("Download & Install ($sizeMb)", fontWeight = FontWeight.SemiBold)
                            }
                        }

                        is OtaUpdateState.ReadyToInstall -> {
                            Button(
                                onClick = { onTriggerInstall(otaState.apkPath) },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = SentinelColors.VerifiedCyan,
                                    contentColor = SentinelColors.OledBlack
                                )
                            ) {
                                Text(
                                    if (otaState.needsInstallPermission) "Open Permission / Install" else "Install APK",
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }

                        is OtaUpdateState.Downloading -> {
                            OutlinedButton(
                                onClick = {},
                                enabled = false,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Downloading ${otaState.progressPercent}%", color = SentinelColors.TextSecondary)
                            }
                        }

                        else -> Unit
                    }
                }
            }
        }
    }
}
