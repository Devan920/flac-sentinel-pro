package com.flacsentinel.pro.ui.settings

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Biotech
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flacsentinel.pro.BuildConfig
import com.flacsentinel.pro.core.model.OtaUpdateState
import com.flacsentinel.pro.core.model.PlaybackControlState
import com.flacsentinel.pro.core.model.PlaybackTier
import com.flacsentinel.pro.core.model.UsbDacInfo
import com.flacsentinel.pro.ui.components.formatShortSpec
import com.flacsentinel.pro.ui.components.springPressScale
import java.util.Locale
import kotlin.math.roundToInt

private val SettingsTopGlow = Color(0xFF162436)
private val SettingsObsidian = Color(0xFF06080C)
private val SettingsCardFill = Color(0xCC111824)
private val SettingsCardBorder = Color(0x1FFFFFFF)
private val SettingsEmerald = Color(0xFF1ED760)
private val SettingsCyan = Color(0xFF38BDF8)
private val SettingsAmber = Color(0xFFFFB454)
private val SettingsDividerColor = Color(0x14FFFFFF)

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    dacName: String,
    dacLocked: Boolean,
    attachedDac: UsbDacInfo?,
    playbackState: PlaybackControlState,
    cueIssueCount: Int,
    mountedRootsCount: Int,
    totalTracksCount: Int,
    bottomInsetPadding: Dp,
    onBack: () -> Unit,
    onOpenFolders: () -> Unit,
    onRescanLibrary: () -> Unit,
    onOpenSignalPath: () -> Unit,
    onRequestUsbPermission: () -> Unit,
    onOpenDeepAudit: () -> Unit,
    onOpenSpectrogramInspector: () -> Unit,
    onOpenCueTools: () -> Unit,
    onOpenMetadataFetcher: () -> Unit,
    onOpenRemoteLibrary: () -> Unit,
    onReplayOnboarding: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val otaState by viewModel.otaState.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current

    var isBatteryUnrestricted by remember { mutableStateOf(viewModel.isIgnoringBatteryOptimizations()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isBatteryUnrestricted = viewModel.isIgnoringBatteryOptimizations()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val backdropBrush = remember {
        Brush.verticalGradient(colors = listOf(SettingsTopGlow, SettingsObsidian))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(backdropBrush)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 10.dp,
                bottom = bottomInsetPadding + 20.dp
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top Bar
            item(key = "settings_topbar") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    IconButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onBack()
                        },
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .border(1.dp, SettingsCardBorder, CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Settings",
                            fontSize = 26.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            letterSpacing = (-0.4).sp
                        )
                        Text(
                            text = "Hi-Res Engine • Forensic Lab • OTA Updates",
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.58f)
                        )
                    }
                }
            }

            // Hero Hardware DAC Card
            item(key = "settings_hero_dac") {
                DacHardwareHeroCard(
                    dacName = dacName,
                    dacLocked = dacLocked,
                    attachedDac = attachedDac,
                    playbackState = playbackState,
                    onOpenSignalPath = onOpenSignalPath,
                    onRequestUsbPermission = onRequestUsbPermission
                )
            }

            // SECTION 1: AUDIO & BIT-PERFECT ENGINE
            item(key = "sec_audio_engine") {
                SettingsGroupSection(title = "AUDIO & BIT-PERFECT ENGINE") {
                    SettingsSwitchRow(
                        title = "Exclusive USB DAC Mode",
                        subtitle = "Direct UAC2 hardware access bypassing Android AudioFlinger",
                        checked = settings.usbExclusiveModeEnabled,
                        onCheckedChange = viewModel::setUsbExclusiveModeEnabled
                    )
                    SettingsGroupDivider()

                    val halTitle = if (Build.VERSION.SDK_INT >= 34) {
                        "Android ${Build.VERSION.RELEASE} Bit-Perfect HAL"
                    } else {
                        "Direct Hardware Mixer Path"
                    }
                    val halSub = when {
                        playbackState.activeTier == PlaybackTier.USB_UAC2_EXCLUSIVE ->
                            "Bypassed via direct USB UAC2 kernel/endpoint transport"
                        playbackState.halMixerBitPerfect ->
                            "Active: ${playbackState.halActiveMixerSummary.ifBlank { "MixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT" }}"
                        playbackState.oboeExclusive ->
                            "AAudio / Oboe Exclusive stream active (${playbackState.oboeSampleRate / 1000} kHz)"
                        else -> "Tap to inspect real-time mixer attributes & hardware path"
                    }
                    SettingsActionRow(
                        icon = Icons.Rounded.GraphicEq,
                        iconTint = if (playbackState.halMixerBitPerfect || playbackState.dacLocked) SettingsEmerald else SettingsCyan,
                        title = halTitle,
                        subtitle = halSub,
                        badge = when {
                            playbackState.halMixerBitPerfect || playbackState.dacLocked -> "LOCKED"
                            playbackState.oboeExclusive -> "EXCLUSIVE"
                            else -> "PATH"
                        },
                        badgeColor = SettingsEmerald,
                        onClick = onOpenSignalPath
                    )
                    SettingsGroupDivider()

                    // Safe Startup Volume Limit Slider
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "USB DAC Safe Startup Volume",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                Text(
                                    text = "Attenuates output before USB URBs start (protects IEMs)",
                                    fontSize = 11.sp,
                                    color = Color.White.copy(alpha = 0.56f)
                                )
                            }
                            Text(
                                text = "${settings.defaultStartupVolumePercent}%",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = SettingsEmerald
                            )
                        }
                        Slider(
                            value = settings.defaultStartupVolumePercent.toFloat().coerceIn(5f, 100f),
                            onValueChange = { raw ->
                                viewModel.setDefaultStartupVolumePercent((raw / 5f).roundToInt() * 5)
                            },
                            valueRange = 5f..100f,
                            steps = 18,
                            colors = SliderDefaults.colors(
                                thumbColor = SettingsEmerald,
                                activeTrackColor = SettingsEmerald,
                                inactiveTrackColor = Color.White.copy(alpha = 0.16f)
                            )
                        )
                    }
                    SettingsGroupDivider()

                    SettingsSwitchRow(
                        title = "Sample Rate Pass-Through",
                        subtitle = "Match DAC clock to native source rate (44.1 – 384 kHz)",
                        checked = settings.sampleRatePassthroughEnabled,
                        onCheckedChange = viewModel::setSampleRatePassthroughEnabled
                    )
                    SettingsGroupDivider()

                    // Max Sample Rate Limit Selector
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Max Output Sample Rate",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val rateOptions = listOf(0 to "Native", 96_000 to "96k", 192_000 to "192k", 384_000 to "384k")
                            rateOptions.forEach { (hz, label) ->
                                val selected = settings.maxOutputSampleRateHz == hz
                                Surface(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.setMaxOutputSampleRateHz(hz)
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) SettingsEmerald else Color.White.copy(alpha = 0.06f),
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) SettingsEmerald else Color.White.copy(alpha = 0.12f)
                                    )
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (selected) SettingsObsidian else Color.White,
                                        maxLines = 1,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                    SettingsGroupDivider()

                    SettingsSwitchRow(
                        title = "32-Bit Float Precision Pipeline",
                        subtitle = "Preserve full headroom for ReplayGain & 24-bit scaling",
                        checked = settings.floatPrecisionEnabled,
                        onCheckedChange = viewModel::setFloatPrecisionEnabled
                    )
                    SettingsGroupDivider()

                    SettingsSwitchRow(
                        title = "Gapless Playback",
                        subtitle = "Zero-sample seam between continuous live or album tracks",
                        checked = settings.gaplessPlaybackEnabled,
                        onCheckedChange = viewModel::setGaplessPlaybackEnabled
                    )
                    SettingsGroupDivider()

                    SettingsSwitchRow(
                        title = "ReplayGain Loudness Normalization",
                        subtitle = "Balance track gain using integrated LUFS / album gain",
                        checked = settings.replayGainEnabled,
                        onCheckedChange = viewModel::setReplayGainEnabled
                    )
                    SettingsGroupDivider()

                    SettingsSwitchRow(
                        title = "Keep Screen On",
                        subtitle = "Prevent sleep while monitoring live spectral & DAC telemetry",
                        checked = settings.keepScreenOnEnabled,
                        onCheckedChange = viewModel::setKeepScreenOnEnabled
                    )
                }
            }

            // SECTION 2: LIBRARY & STORAGE
            item(key = "sec_library_storage") {
                SettingsGroupSection(title = "LIBRARY & STORAGE") {
                    SettingsActionRow(
                        icon = Icons.Rounded.FolderOpen,
                        iconTint = SettingsEmerald,
                        title = "Manage Music Folders",
                        subtitle = "$mountedRootsCount SAF storage folder${if (mountedRootsCount == 1) "" else "s"} mounted",
                        onClick = onOpenFolders
                    )
                    SettingsGroupDivider()

                    SettingsActionRow(
                        icon = Icons.Rounded.Refresh,
                        iconTint = SettingsCyan,
                        title = "Rescan Music Library",
                        subtitle = "$totalTracksCount lossless masters indexed in Room WAL cache",
                        onClick = onRescanLibrary
                    )
                    SettingsGroupDivider()

                    SettingsSwitchRow(
                        title = "Auto-Group Multi-Disc Albums",
                        subtitle = "Merge Disc 1 / CD 2 folders & featured artists under Album Artist",
                        checked = settings.autoGroupAlbums,
                        onCheckedChange = viewModel::setAutoGroupAlbums
                    )
                    SettingsGroupDivider()

                    SettingsSwitchRow(
                        title = "Include Lossy M4A (AAC)",
                        subtitle = "Keep standard Apple AAC .m4a alongside lossless Apple ALAC",
                        checked = settings.includeLossyM4a,
                        onCheckedChange = viewModel::setIncludeLossyM4a
                    )
                    SettingsGroupDivider()

                    SettingsActionRow(
                        icon = Icons.Rounded.CloudQueue,
                        iconTint = SettingsCyan,
                        title = "Remote / NAS Lossless Servers",
                        subtitle = "Connect Subsonic, Navidrome, or Plex high-res endpoints",
                        onClick = onOpenRemoteLibrary
                    )
                }
            }

            // SECTION 3: FORENSIC AUDIO LAB
            item(key = "sec_forensic_lab") {
                SettingsGroupSection(title = "FORENSIC AUDIO LAB") {
                    SettingsActionRow(
                        icon = Icons.Rounded.Biotech,
                        iconTint = SettingsEmerald,
                        title = "Deep FFT Integrity Audit",
                        subtitle = "Detect upsampled lossless fakes, MD5/CRC faults & export reports",
                        onClick = onOpenDeepAudit
                    )
                    SettingsGroupDivider()

                    SettingsActionRow(
                        icon = Icons.Rounded.Analytics,
                        iconTint = SettingsCyan,
                        title = "Pinch-to-Zoom Spectrogram",
                        subtitle = "SoX 120 dB FFT waterfall inspector & A/B wipe comparator",
                        onClick = onOpenSpectrogramInspector
                    )
                    SettingsGroupDivider()

                    SettingsActionRow(
                        icon = Icons.Rounded.Album,
                        iconTint = SettingsAmber,
                        title = "CUE Sheet Validator & Splitter",
                        subtitle = if (cueIssueCount > 0) "$cueIssueCount CUE alignment warning${if (cueIssueCount == 1) "" else "s"} detected" else "Verify single-image FLAC + .cue index boundaries",
                        badge = if (cueIssueCount > 0) "$cueIssueCount" else null,
                        badgeColor = SettingsAmber,
                        onClick = onOpenCueTools
                    )
                    SettingsGroupDivider()

                    SettingsActionRow(
                        icon = Icons.Rounded.Verified,
                        iconTint = SettingsEmerald,
                        title = "Auto-Fetch Cover Art & Tags",
                        subtitle = "AcoustID Chromaprint fingerprint lookup + MusicBrainz artwork",
                        onClick = onOpenMetadataFetcher
                    )
                    SettingsGroupDivider()

                    SettingsSwitchRow(
                        title = "Auto Spectral Verification on Scan",
                        subtitle = "Run KissFFT ultrasonic cutoff check automatically for new imports",
                        checked = settings.autoVerifySpectralIntegrity,
                        onCheckedChange = viewModel::setAutoVerifySpectralIntegrity
                    )
                }
            }

            // SECTION 4: APP UPDATES & ABOUT
            item(key = "sec_updates_about") {
                SettingsGroupSection(title = "APP UPDATES & ABOUT") {
                    OtaVersionRow(
                        otaState = otaState,
                        onCheckUpdates = { viewModel.checkForUpdates(silent = false) },
                        onDownloadUpdate = viewModel::downloadAndInstallUpdate,
                        onInstallReady = viewModel::triggerInstall
                    )
                    SettingsGroupDivider()

                    SettingsActionRow(
                        icon = Icons.Rounded.BatteryChargingFull,
                        iconTint = if (isBatteryUnrestricted) SettingsEmerald else SettingsAmber,
                        title = "Background Playback Protection",
                        subtitle = if (isBatteryUnrestricted) {
                            "Battery optimization disabled — crackle-free USB background audio"
                        } else {
                            "Recommended: Allow Unrestricted usage so Android won't pause DACs"
                        },
                        badge = if (isBatteryUnrestricted) "UNRESTRICTED" else "FIX",
                        badgeColor = if (isBatteryUnrestricted) SettingsEmerald else SettingsAmber,
                        onClick = { viewModel.requestIgnoreBatteryOptimizations() }
                    )
                    SettingsGroupDivider()

                    SettingsActionRow(
                        icon = Icons.Rounded.Info,
                        iconTint = Color.White.copy(alpha = 0.78f),
                        title = "Replay Onboarding Tour",
                        subtitle = "Review bit-perfect audio routing & forensic tool walkthrough",
                        onClick = onReplayOnboarding
                    )
                    SettingsGroupDivider()

                    // Developer & Engine Credits Footer
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "FLAC Sentinel Pro v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = "Developed by Devanarayanan",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SettingsEmerald
                        )
                        Text(
                            text = "Audio Stack: libFLAC, ALAC (MediaCodec), Google Oboe, KissFFT",
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.56f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DacHardwareHeroCard(
    dacName: String,
    dacLocked: Boolean,
    attachedDac: UsbDacInfo?,
    playbackState: PlaybackControlState,
    onOpenSignalPath: () -> Unit,
    onRequestUsbPermission: () -> Unit
) {
    val activeTitle = attachedDac?.productName?.takeIf { it.isNotBlank() }
        ?: dacName.ifBlank { "Internal Audio Output" }
    val statusLabel = when {
        playbackState.activeTier == PlaybackTier.USB_UAC2_EXCLUSIVE && dacLocked -> "USB UAC2 LOCKED"
        playbackState.activeTier == PlaybackTier.ANDROID_BIT_PERFECT_HAL -> "BIT-PERFECT HAL"
        dacLocked -> "OBOE EXCLUSIVE"
        attachedDac?.isAttached == true -> "USB DAC READY"
        else -> "STANDBY"
    }
    val statusColor = if (dacLocked || attachedDac?.isExclusiveClaimed == true) SettingsEmerald else SettingsCyan
    val needsUsbPerm = attachedDac?.isAttached == true && !attachedDac.hasPermission

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Color(0xD9121B28),
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(statusColor.copy(alpha = 0.16f))
                        .border(1.dp, statusColor.copy(alpha = 0.42f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (attachedDac?.isAttached == true) Icons.Rounded.Usb else Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(25.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = activeTitle,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (playbackState.sampleRate > 0) {
                            "Output ${formatShortSpec(playbackState.bitDepth, playbackState.sampleRate)} • DSP ${if (playbackState.dspBypassed) "Bypassed" else "Active"}"
                        } else {
                            "Waiting for lossless playback stream"
                        },
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.65f)
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(statusColor.copy(alpha = 0.16f))
                        .border(1.dp, statusColor.copy(alpha = 0.45f), CircleShape)
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = statusLabel,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = statusColor
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    onClick = onOpenSignalPath,
                    modifier = Modifier.weight(1f),
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                ) {
                    Text(
                        text = "Inspect Signal Path",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 9.dp)
                    )
                }

                if (needsUsbPerm) {
                    Button(
                        onClick = onRequestUsbPermission,
                        modifier = Modifier.weight(1f),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SettingsEmerald,
                            contentColor = SettingsObsidian
                        ),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        Text(
                            text = "Grant USB Access",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OtaVersionRow(
    otaState: OtaUpdateState,
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: (com.flacsentinel.pro.core.model.OtaReleaseInfo) -> Unit,
    onInstallReady: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(SettingsEmerald.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                    tint = SettingsEmerald,
                    modifier = Modifier.size(19.dp)
                )
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Software Update",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
                val statusSub = when (otaState) {
                    OtaUpdateState.Idle -> "Installed v${BuildConfig.VERSION_NAME} (Tap to check GitHub Releases)"
                    OtaUpdateState.Checking -> "Checking Devan920/flac-sentinel-pro..."
                    is OtaUpdateState.UpToDate -> "Up to date on v${otaState.currentVersion}"
                    is OtaUpdateState.UpdateAvailable -> "v${otaState.release.versionName} available"
                    is OtaUpdateState.Downloading -> "Downloading ${otaState.progressPercent}%..."
                    is OtaUpdateState.ReadyToInstall -> "Ready to install v${otaState.release.versionName}"
                    is OtaUpdateState.Error -> otaState.message
                }
                Text(
                    text = statusSub,
                    fontSize = 11.sp,
                    color = if (otaState is OtaUpdateState.UpdateAvailable || otaState is OtaUpdateState.ReadyToInstall) {
                        SettingsEmerald
                    } else {
                        Color.White.copy(alpha = 0.58f)
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            when (otaState) {
                OtaUpdateState.Checking -> {
                    CircularProgressIndicator(
                        color = SettingsEmerald,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp)
                    )
                }
                is OtaUpdateState.UpdateAvailable -> {
                    Button(
                        onClick = { onDownloadUpdate(otaState.release) },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SettingsEmerald,
                            contentColor = SettingsObsidian
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Update", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                is OtaUpdateState.ReadyToInstall -> {
                    Button(
                        onClick = { onInstallReady(otaState.apkPath) },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SettingsEmerald,
                            contentColor = SettingsObsidian
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Install", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                is OtaUpdateState.UpToDate -> {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Up to date",
                        tint = SettingsEmerald,
                        modifier = Modifier.size(20.dp)
                    )
                }
                is OtaUpdateState.Downloading -> Unit
                else -> {
                    Surface(
                        onClick = onCheckUpdates,
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.08f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                    ) {
                        Text(
                            text = "Check",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        if (otaState is OtaUpdateState.Downloading) {
            LinearProgressIndicator(
                progress = { (otaState.progressPercent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = SettingsEmerald,
                trackColor = Color.White.copy(alpha = 0.14f)
            )
        }
    }
}

@Composable
private fun SettingsGroupSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.2.sp,
            color = Color.White.copy(alpha = 0.50f),
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = SettingsCardFill,
            border = BorderStroke(1.dp, SettingsCardBorder)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsGroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.7.dp,
        color = SettingsDividerColor
    )
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = Color.White.copy(alpha = 0.56f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(it)
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = SettingsObsidian,
                checkedTrackColor = SettingsEmerald,
                uncheckedThumbColor = Color.White.copy(alpha = 0.80f),
                uncheckedTrackColor = Color.White.copy(alpha = 0.14f),
                uncheckedBorderColor = Color.White.copy(alpha = 0.25f)
            )
        )
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    badge: String? = null,
    badgeColor: Color = SettingsEmerald,
    onClick: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .springPressScale(interactionSource, pressedScale = 0.985f)
            .clickable(
                interactionSource = interactionSource,
                indication = null
            ) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconTint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(18.dp)
            )
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = Color.White.copy(alpha = 0.56f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (!badge.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(badgeColor.copy(alpha = 0.16f))
                    .border(0.8.dp, badgeColor.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = badge,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = badgeColor
                )
            }
        }

        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.40f),
            modifier = Modifier.size(18.dp)
        )
    }
}
