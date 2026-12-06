package com.flacsentinel.pro.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.flacsentinel.pro.core.model.UsbDacInfo
import java.util.Locale

private val SettingsEmerald = Color(0xFF1ED760)
private val SettingsAmber = Color(0xFFFFB454)
private val SettingsObsidian = Color(0xFF06080C)

private data class SampleRateOption(
    val rateHz: Int,
    val label: String
)

private val MAX_SAMPLE_RATE_OPTIONS = listOf(
    SampleRateOption(0, "Native (Auto)"),
    SampleRateOption(96000, "96 kHz"),
    SampleRateOption(192000, "192 kHz"),
    SampleRateOption(384000, "384 kHz")
)

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    dacName: String,
    dacLocked: Boolean,
    attachedDac: UsbDacInfo? = null,
    playbackState: PlaybackControlState = PlaybackControlState(),
    cueIssueCount: Int,
    mountedRootsCount: Int = 0,
    totalTracksCount: Int = 0,
    bottomInsetPadding: Dp,
    onBack: () -> Unit,
    onOpenFolders: () -> Unit = {},
    onRescanLibrary: () -> Unit = {},
    onOpenSignalPath: () -> Unit,
    onRequestUsbPermission: () -> Unit = {},
    onOpenDeepAudit: () -> Unit = {},
    onOpenSpectrogramInspector: () -> Unit = {},
    onOpenCueTools: () -> Unit = {},
    onOpenMetadataFetcher: () -> Unit = {},
    onOpenRemoteLibrary: () -> Unit = {},
    onReplayOnboarding: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val otaState by viewModel.otaState.collectAsStateWithLifecycle()

    var rateMenuExpanded by remember { mutableStateOf(false) }
    var isBatteryUnrestricted by remember {
        mutableStateOf(viewModel.isIgnoringBatteryOptimizations())
    }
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

    val ambientBrush = remember {
        Brush.verticalGradient(
            colors = listOf(
                Color(0xFF131F30),
                Color(0xFF080B10),
                SettingsObsidian
            )
        )
    }

    val statusTopPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val selectedRateLabel = MAX_SAMPLE_RATE_OPTIONS
        .firstOrNull { it.rateHz == settings.maxOutputSampleRateHz }
        ?.label ?: "Native (Auto)"

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ambientBrush)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = statusTopPadding + 10.dp,
                bottom = bottomInsetPadding + 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // 1. Flagship Top Bar
            item(key = "settings_top_bar") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onBack()
                        },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Text(
                        text = "Settings",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White
                    )
                }
            }

            // 2. Hero DAC & Engine Status Card
            item(key = "settings_hero_dac_card") {
                val isUsbAttached = attachedDac?.isAttached == true
                val isUsbPermissionGranted = attachedDac?.hasPermission == true
                val isUsbExclusiveActive = isUsbAttached && isUsbPermissionGranted && settings.usbExclusiveModeEnabled
                val isUsbPendingOrDenied = isUsbAttached && (!isUsbPermissionGranted || !settings.usbExclusiveModeEnabled)

                val lockedRateHz = playbackState.oboeSampleRate.takeIf { it > 0 }
                    ?: playbackState.sampleRate.takeIf { it > 0 }
                    ?: 44100
                val lockedRateLabel = if (lockedRateHz % 1000 == 0) {
                    "${lockedRateHz / 1000} kHz"
                } else {
                    String.format(Locale.US, "%.1f kHz", lockedRateHz / 1000.0)
                }
                val lockedBits = playbackState.bitDepth.takeIf { it > 0 } ?: 24
                val realDacProductName = attachedDac?.productName?.takeIf { it.isNotBlank() } ?: dacName

                val cardTint = when {
                    isUsbExclusiveActive -> SettingsEmerald
                    isUsbAttached && attachedDac?.permissionDenied == true -> SettingsAmber
                    else -> Color.White.copy(alpha = 0.78f)
                }
                val cardBg = if (isUsbExclusiveActive) {
                    SettingsEmerald.copy(alpha = 0.09f)
                } else if (isUsbPendingOrDenied) {
                    SettingsAmber.copy(alpha = 0.07f)
                } else {
                    Color.White.copy(alpha = 0.06f)
                }
                val cardBorder = if (isUsbExclusiveActive) {
                    SettingsEmerald.copy(alpha = 0.50f)
                } else if (isUsbPendingOrDenied) {
                    SettingsAmber.copy(alpha = 0.42f)
                } else {
                    Color.White.copy(alpha = 0.14f)
                }

                val statusHeader = when {
                    isUsbExclusiveActive && dacLocked -> "BIT-PERFECT ENGINE • HARDWARE LOCKED"
                    isUsbExclusiveActive -> "BIT-PERFECT ENGINE • USB DAC EXCLUSIVE"
                    isUsbAttached && attachedDac?.permissionDenied == true -> "BIT-PERFECT ENGINE • USB PERMISSION DENIED"
                    isUsbAttached && !isUsbPermissionGranted -> "BIT-PERFECT ENGINE • USB PERMISSION REQUIRED"
                    else -> "BIT-PERFECT ENGINE • STANDBY"
                }

                val primaryHeadline = when {
                    isUsbExclusiveActive -> realDacProductName
                    else -> "INTERNAL / OS MIXER"
                }

                val secondaryLine = when {
                    isUsbExclusiveActive -> {
                        val ratesNote = attachedDac?.supportedSampleRates
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { "${it.first() / 1000}–${it.last() / 1000} kHz" }
                            ?: "Direct PCM"
                        "${lockedBits}-BIT / $lockedRateLabel • USB DAC EXCLUSIVE · $ratesNote"
                    }
                    isUsbAttached && !isUsbPermissionGranted ->
                        "$realDacProductName detected · Tap to grant UsbManager access"
                    isUsbAttached ->
                        "$realDacProductName · Exclusive USB DAC Mode disabled"
                    else ->
                        "${lockedBits}-BIT / $lockedRateLabel • ${if (dacName.contains("Oboe", ignoreCase = true)) dacName else "$dacName • Oboe Fallback"}"
                }

                Surface(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (isUsbAttached && !isUsbPermissionGranted) {
                            onRequestUsbPermission()
                        } else {
                            onOpenSignalPath()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = cardBg,
                    border = BorderStroke(1.dp, cardBorder)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (isUsbExclusiveActive) SettingsEmerald.copy(alpha = 0.16f)
                                    else Color.White.copy(alpha = 0.08f)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isUsbAttached) Icons.Rounded.Usb else Icons.Rounded.Memory,
                                contentDescription = null,
                                tint = if (isUsbExclusiveActive) SettingsEmerald else cardTint,
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Verified,
                                    contentDescription = null,
                                    tint = if (isUsbExclusiveActive) SettingsEmerald else cardTint,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = statusHeader,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.7.sp,
                                    color = if (isUsbExclusiveActive) SettingsEmerald else cardTint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = primaryHeadline,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = secondaryLine,
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.68f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "Signal Path",
                            tint = if (isUsbExclusiveActive) SettingsEmerald.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.55f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            // 3. Section 1: HI-RES AUDIO & USB DAC OUTPUT
            item(key = "section_hi_res_dac") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader("HI-RES AUDIO & USB DAC OUTPUT")

                    GroupedSettingsCard {
                        SettingsSwitchRow(
                            icon = Icons.Rounded.Usb,
                            title = "Exclusive USB DAC Mode",
                            subtitle = "Bypass Android OS audio mixer for bit-perfect hardware DAC output",
                            checked = settings.usbExclusiveModeEnabled,
                            onCheckedChange = { enabled ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.setUsbExclusiveModeEnabled(enabled)
                            }
                        )

                        GroupRowDivider()

                        SettingsSwitchRow(
                            icon = Icons.Rounded.Speed,
                            title = "Bit-Perfect Sample Rate Pass-Through",
                            subtitle = "Match hardware DAC clock directly to source rate (44.1 kHz – 384 kHz) without resampling",
                            checked = settings.sampleRatePassthroughEnabled,
                            onCheckedChange = { enabled ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.setSampleRatePassthroughEnabled(enabled)
                            }
                        )

                        GroupRowDivider()

                        // Interactive Max Output Sample Rate Selector Row
                        Box {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        rateMenuExpanded = true
                                    }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SettingsRowIcon(icon = Icons.Rounded.HighQuality)
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = "Max Output Sample Rate",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )
                                    Text(
                                        text = "Ceiling when USB DAC clock scaling is active",
                                        fontSize = 12.sp,
                                        color = Color.White.copy(alpha = 0.58f)
                                    )
                                }
                                Surface(
                                    shape = CircleShape,
                                    color = SettingsEmerald.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, SettingsEmerald.copy(alpha = 0.40f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = selectedRateLabel,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SettingsEmerald
                                        )
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = null,
                                            tint = SettingsEmerald,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }

                            DropdownMenu(
                                expanded = rateMenuExpanded,
                                onDismissRequest = { rateMenuExpanded = false },
                                containerColor = Color(0xFF141D2A)
                            ) {
                                MAX_SAMPLE_RATE_OPTIONS.forEach { option ->
                                    val selected = option.rateHz == settings.maxOutputSampleRateHz
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = option.label,
                                                color = if (selected) SettingsEmerald else Color.White,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        trailingIcon = {
                                            if (selected) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = SettingsEmerald,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        },
                                        onClick = {
                                            rateMenuExpanded = false
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.setMaxOutputSampleRateHz(option.rateHz)
                                        }
                                    )
                                }
                            }
                        }

                        GroupRowDivider()

                        SettingsSwitchRow(
                            icon = Icons.Rounded.Tune,
                            title = "Floating-Point / 32-Bit Precision",
                            subtitle = "High-headroom internal DSP processing",
                            checked = settings.floatPrecisionEnabled,
                            onCheckedChange = { enabled ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.setFloatPrecisionEnabled(enabled)
                            }
                        )

                        GroupRowDivider()

                        SettingsActionRow(
                            icon = Icons.Rounded.Memory,
                            title = "Signal Path & Clock Telemetry",
                            subtitle = "Inspect Oboe Exclusive / UAC2 mixer hardware state",
                            trailingIcon = Icons.Rounded.ChevronRight,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenSignalPath()
                            }
                        )
                    }
                }
            }

            // 4. Section 2: PLAYBACK, GAPLESS & PROTECTION
            item(key = "section_playback_gapless") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader("PLAYBACK, GAPLESS & PROTECTION")

                    GroupedSettingsCard {
                        SettingsSwitchRow(
                            icon = Icons.Rounded.GraphicEq,
                            title = "Gapless Playback",
                            subtitle = "Zero-silence seamless transitions between album tracks",
                            checked = settings.gaplessPlaybackEnabled,
                            onCheckedChange = { enabled ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.setGaplessPlaybackEnabled(enabled)
                            }
                        )

                        GroupRowDivider()

                        SettingsSwitchRow(
                            icon = Icons.Rounded.AutoAwesome,
                            title = "Volume Normalization / ReplayGain",
                            subtitle = if (settings.replayGainEnabled) {
                                "LUFS loudness normalization (-16 dB target)"
                            } else {
                                "Disabled for Bit-Perfect"
                            },
                            checked = settings.replayGainEnabled,
                            onCheckedChange = { enabled ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.setReplayGainEnabled(enabled)
                            }
                        )

                        GroupRowDivider()

                        SettingsSwitchRow(
                            icon = Icons.Rounded.BrightnessHigh,
                            title = "Keep Screen On While Playing",
                            subtitle = "Keep live telemetry and artwork illuminated during playback",
                            checked = settings.keepScreenOnEnabled,
                            onCheckedChange = { enabled ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.setKeepScreenOnEnabled(enabled)
                            }
                        )

                        GroupRowDivider()

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.requestIgnoreBatteryOptimizations()
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SettingsRowIcon(icon = Icons.Rounded.BatteryChargingFull)
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Background Playback Protection",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                Text(
                                    text = if (isBatteryUnrestricted) {
                                        "Unrestricted battery active — crackle-free background audio"
                                    } else {
                                        "Tap to exempt FLAC Sentinel Pro from Android Doze throttling"
                                    },
                                    fontSize = 12.sp,
                                    color = Color.White.copy(alpha = 0.58f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            val pillColor = if (isBatteryUnrestricted) SettingsEmerald else SettingsAmber
                            Surface(
                                shape = CircleShape,
                                color = pillColor.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, pillColor.copy(alpha = 0.42f))
                            ) {
                                Text(
                                    text = if (isBatteryUnrestricted) "UNRESTRICTED" else "RESTRICTED",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = pillColor,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 5. Section 3: FORENSIC TOOLS & LIBRARY
            item(key = "section_verification_library") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader("FORENSIC TOOLS & LIBRARY")

                    GroupedSettingsCard {
                        SettingsActionRow(
                            icon = Icons.Rounded.Analytics,
                            title = "Deep FFT Library Audit",
                            subtitle = "Batch-scan every track for upsampled lossy transcodes & CRC/MD5 health",
                            trailingIcon = Icons.Rounded.ChevronRight,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenDeepAudit()
                            }
                        )

                        GroupRowDivider()

                        SettingsActionRow(
                            icon = Icons.Rounded.GraphicEq,
                            title = "Pinch-to-Zoom Spectrogram",
                            subtitle = "STFT frequency inspector & dual-track A/B wipe comparison",
                            trailingIcon = Icons.Rounded.ChevronRight,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenSpectrogramInspector()
                            }
                        )

                        GroupRowDivider()

                        SettingsActionRow(
                            icon = Icons.AutoMirrored.Rounded.QueueMusic,
                            title = "CUE Sheet Repair & Track Splitter",
                            subtitle = if (cueIssueCount > 0) {
                                "$cueIssueCount CUE linkage issue${if (cueIssueCount == 1) "" else "s"} detected — tap to repair or split"
                            } else {
                                "Split single-file album images & repair CUE sheets"
                            },
                            trailingIcon = Icons.Rounded.ChevronRight,
                            trailingTint = if (cueIssueCount > 0) SettingsAmber else Color.White.copy(alpha = 0.50f),
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenCueTools()
                            }
                        )

                        GroupRowDivider()

                        SettingsActionRow(
                            icon = Icons.Rounded.Album,
                            title = "Metadata & Cover Art Fetcher",
                            subtitle = "Fetch missing album artwork, MusicBrainz tags & LRC lyrics",
                            trailingIcon = Icons.Rounded.ChevronRight,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenMetadataFetcher()
                            }
                        )

                        GroupRowDivider()

                        SettingsActionRow(
                            icon = Icons.Rounded.CloudDownload,
                            title = "Remote Library Bridge",
                            subtitle = "Stream lossless FLAC from Navidrome, Subsonic & WebDAV servers",
                            trailingIcon = Icons.Rounded.ChevronRight,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenRemoteLibrary()
                            }
                        )

                        GroupRowDivider()

                        SettingsSwitchRow(
                            icon = Icons.Rounded.Verified,
                            title = "Auto-Verify Spectral Integrity",
                            subtitle = "Automatically flag fake MP3-to-FLAC upscaled tracks during scan",
                            checked = settings.autoVerifySpectralIntegrity,
                            onCheckedChange = { enabled ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.setAutoVerifySpectralIntegrity(enabled)
                            }
                        )

                        GroupRowDivider()

                        SettingsActionRow(
                            icon = Icons.Rounded.FolderOpen,
                            title = "Manage Music Folders",
                            subtitle = "$mountedRootsCount mounted folder${if (mountedRootsCount == 1) "" else "s"} • $totalTracksCount indexed tracks",
                            trailingIcon = Icons.Rounded.ChevronRight,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenFolders()
                            }
                        )

                        GroupRowDivider()

                        SettingsActionRow(
                            icon = Icons.Rounded.Refresh,
                            title = "Rescan Audio Library",
                            subtitle = "Re-index mounted folders & run integrity check",
                            trailingIcon = Icons.Rounded.Refresh,
                            trailingTint = SettingsEmerald,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onRescanLibrary()
                            }
                        )
                    }
                }
            }

            // 6. Section 4: ABOUT & CREDITS
            item(key = "section_about") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader("ABOUT & CREDITS")

                    GroupedSettingsCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SettingsRowIcon(icon = Icons.Rounded.Info)
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = "FLAC Sentinel Pro • Native Oboe Audio Engine",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                Text(
                                    text = "Version ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) • libFLAC · KissFFT · USB UAC2",
                                    fontSize = 12.sp,
                                    color = Color.White.copy(alpha = 0.58f)
                                )
                            }
                        }

                        GroupRowDivider()

                        val otaSubtitle = when (val st = otaState) {
                            OtaUpdateState.Idle -> "Check GitHub Releases for app updates"
                            OtaUpdateState.Checking -> "Checking for updates..."
                            is OtaUpdateState.UpToDate -> "Up to date (v${st.currentVersion})"
                            is OtaUpdateState.UpdateAvailable -> "Update available: ${st.release.tagName}"
                            is OtaUpdateState.Downloading -> "Downloading update ${st.progressPercent}%..."
                            is OtaUpdateState.ReadyToInstall -> "Ready to install ${st.release.tagName}"
                            is OtaUpdateState.Error -> st.message
                        }

                        SettingsActionRow(
                            icon = Icons.Rounded.SystemUpdate,
                            title = "Software Update",
                            subtitle = otaSubtitle,
                            trailingIcon = Icons.Rounded.ChevronRight,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.checkForUpdates(silent = false)
                            }
                        )

                        GroupRowDivider()

                        SettingsActionRow(
                            icon = Icons.Rounded.PlayCircle,
                            title = "Replay Onboarding Tour",
                            subtitle = "Review bit-perfect audio routing and forensic tools guide",
                            trailingIcon = Icons.Rounded.ChevronRight,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onReplayOnboarding()
                            }
                        )

                        GroupRowDivider()

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SettingsRowIcon(icon = Icons.Rounded.Code)
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Credits",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                Text(
                                    text = "Developed by Devanarayanan",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = SettingsEmerald
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.2.sp,
        color = Color.White.copy(alpha = 0.50f),
        modifier = Modifier.padding(horizontal = 6.dp)
    )
}

@Composable
private fun GroupedSettingsCard(
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Color.White.copy(alpha = 0.06f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            content = content
        )
    }
}

@Composable
private fun GroupRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 1.dp,
        color = Color.White.copy(alpha = 0.07f)
    )
}

@Composable
private fun SettingsRowIcon(icon: ImageVector) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(SettingsEmerald.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = SettingsEmerald,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsRowIcon(icon = icon)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = Color.White.copy(alpha = 0.58f)
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = SettingsEmerald,
                checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = Color.White.copy(alpha = 0.85f),
                uncheckedTrackColor = Color.White.copy(alpha = 0.16f),
                uncheckedBorderColor = Color.White.copy(alpha = 0.22f)
            )
        )
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    trailingIcon: ImageVector,
    trailingTint: Color = Color.White.copy(alpha = 0.50f),
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsRowIcon(icon = icon)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.58f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = trailingIcon,
            contentDescription = null,
            tint = trailingTint,
            modifier = Modifier.size(20.dp)
        )
    }
}
