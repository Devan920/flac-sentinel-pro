package com.flacsentinel.pro.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.flacsentinel.pro.core.di.SentinelContainer
import com.flacsentinel.pro.core.model.OtaUpdateState
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.ui.components.LiquidGlassCard
import com.flacsentinel.pro.ui.cue.CueForensicsSheet
import com.flacsentinel.pro.ui.dashboard.DashboardViewModel
import com.flacsentinel.pro.ui.folders.FoldersScreen
import com.flacsentinel.pro.ui.library.LibraryScreen
import com.flacsentinel.pro.ui.lyrics.SyncedLyricsScreen
import com.flacsentinel.pro.ui.onboarding.OnboardingScreen
import com.flacsentinel.pro.ui.onboarding.SplashScreen
import com.flacsentinel.pro.ui.player.MiniPlayerBar
import com.flacsentinel.pro.ui.player.NowPlayingScreen
import com.flacsentinel.pro.ui.player.PlayerViewModel
import com.flacsentinel.pro.ui.player.SignalPathModalSheet
import com.flacsentinel.pro.ui.remote.RemoteLibrarySheet
import com.flacsentinel.pro.ui.settings.DeepAuditDialog
import com.flacsentinel.pro.ui.settings.OtaUpdateDialog
import com.flacsentinel.pro.ui.settings.SettingsScreen
import com.flacsentinel.pro.ui.settings.SettingsViewModel
import com.flacsentinel.pro.ui.spectrogram.SpectrogramCompareMode
import com.flacsentinel.pro.ui.spectrogram.SpectrogramScreen
import com.flacsentinel.pro.ui.spectrogram.SpectrogramViewModel
import com.flacsentinel.pro.ui.tagger.BatchTaggerSheet
import com.flacsentinel.pro.ui.theme.SentinelColors
import com.flacsentinel.pro.ui.theme.SentinelTheme
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private object SentinelRoutes {
    const val SPLASH = "splash"
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val FOLDERS = "folders"
    const val SPECTROGRAM = "spectrogram"
    const val SETTINGS = "settings"
    const val NOW_PLAYING = "now_playing"
    const val LYRICS = "lyrics"
}

private enum class PrimaryTab(val route: String, val label: String, val icon: ImageVector) {
    HOME(SentinelRoutes.HOME, "Library", Icons.Rounded.LibraryMusic),
    FOLDERS(SentinelRoutes.FOLDERS, "Folders", Icons.Rounded.Folder),
    SETTINGS(SentinelRoutes.SETTINGS, "Settings", Icons.Rounded.Settings)
}

@Composable
fun SentinelRoot(
    container: SentinelContainer,
    modifier: Modifier = Modifier
) {
    SentinelTheme {
        val navController = rememberNavController()
        val navBackStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = navBackStackEntry?.destination?.route ?: SentinelRoutes.SPLASH

        val dashboardVm: DashboardViewModel = viewModel(
            factory = remember(container) { DashboardViewModel.Factory(container) }
        )
        val spectrogramVm: SpectrogramViewModel = viewModel(
            factory = remember(container) { SpectrogramViewModel.Factory(container) }
        )
        val playerVm: PlayerViewModel = viewModel(
            factory = remember(container) { PlayerViewModel.Factory(container) }
        )
        val settingsVm: SettingsViewModel = viewModel(
            factory = remember(container) { SettingsViewModel.Factory(container) }
        )

        val dashboardState by dashboardVm.uiState.collectAsStateWithLifecycle()
        val playbackState by playerVm.playbackState.collectAsStateWithLifecycle()
        val currentTrack by playerVm.currentTrack.collectAsStateWithLifecycle()
        val attachedDac by playerVm.attachedDac.collectAsStateWithLifecycle()
        val abState by playerVm.abState.collectAsStateWithLifecycle()
        val otaState by settingsVm.otaState.collectAsStateWithLifecycle()
        val userSettings by settingsVm.settings.collectAsStateWithLifecycle()
        val hardwareVolumeHud by playerVm.hardwareVolumeHud.collectAsStateWithLifecycle()
        val crashDialogText by container.crashDialogMessage.collectAsStateWithLifecycle()

        var isVolumeHudVisible by remember { mutableStateOf(false) }
        LaunchedEffect(hardwareVolumeHud?.eventId) {
            if (hardwareVolumeHud != null) {
                isVolumeHudVisible = true
                delay(2_000L)
                isVolumeHudVisible = false
            }
        }

        var isBatteryUnrestricted by remember {
            mutableStateOf(settingsVm.isIgnoringBatteryOptimizations())
        }
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    isBatteryUnrestricted = settingsVm.isIgnoringBatteryOptimizations()
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        LaunchedEffect(Unit) {
            settingsVm.checkForUpdates(silent = true)
        }

        var showSignalPathSheet by remember { mutableStateOf(false) }
        var showDeepAudit by remember { mutableStateOf(false) }
        var showCueSheet by remember { mutableStateOf(false) }
        var showRemoteSheet by remember { mutableStateOf(false) }
        var batchTaggerTracks by remember { mutableStateOf<List<TrackUiModel>?>(null) }

        var stagedTrackA by remember { mutableStateOf<TrackUiModel?>(null) }
        var stagedTrackB by remember { mutableStateOf<TrackUiModel?>(null) }

        val snackbarHostState = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()

        fun showMessage(msg: String) {
            scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(msg)
            }
        }

        fun assignTrackA(track: TrackUiModel) {
            stagedTrackA = track
            spectrogramVm.loadTrackA(track, switchToSingleA = false)
            val b = stagedTrackB ?: abState.trackB
            if (b != null) {
                scope.launch {
                    runCatching { playerVm.loadAbComparison(track, b, abState.lufsMatched) }
                }
                showMessage("Track A staged (${track.title})")
            } else {
                showMessage("Track A staged: ${track.title}")
            }
        }

        fun assignTrackB(track: TrackUiModel) {
            stagedTrackB = track
            spectrogramVm.loadTrackB(track, switchToAbIfBothReady = false)
            val a = stagedTrackA ?: abState.trackA
            if (a != null) {
                scope.launch {
                    runCatching { playerVm.loadAbComparison(a, track, abState.lufsMatched) }
                }
                showMessage("Track B staged (${track.title})")
            } else {
                showMessage("Track B staged: ${track.title}")
            }
        }

        fun openSpectrogramFor(track: TrackUiModel?) {
            val target = track ?: currentTrack ?: dashboardState.tracks.firstOrNull()
            if (target != null) {
                stagedTrackA = target
                spectrogramVm.loadTrackA(target, switchToSingleA = true)
                spectrogramVm.setCompareMode(SpectrogramCompareMode.SINGLE)
                spectrogramVm.setActiveSingleSlot(false)
            }
            navigateSafe(navController, SentinelRoutes.SPECTROGRAM)
        }

        fun openAbSpectrogram() {
            val a = stagedTrackA ?: abState.trackA
            val b = stagedTrackB ?: abState.trackB
            spectrogramVm.loadAbPair(a, b)
            if (a != null && b != null) {
                spectrogramVm.setCompareMode(SpectrogramCompareMode.WIPE)
            }
            navigateSafe(navController, SentinelRoutes.SPECTROGRAM)
        }

        val localView = LocalView.current
        DisposableEffect(localView, userSettings.keepScreenOnEnabled, playbackState.isPlaying) {
            val shouldKeepOn = userSettings.keepScreenOnEnabled && playbackState.isPlaying
            localView.keepScreenOn = shouldKeepOn
            onDispose { localView.keepScreenOn = false }
        }

        val isIntroScreen = currentRoute == SentinelRoutes.SPLASH || currentRoute == SentinelRoutes.ONBOARDING
        val isPlayerOrLyrics = currentRoute == SentinelRoutes.NOW_PLAYING || currentRoute == SentinelRoutes.LYRICS
        val isObsidianScreen = currentRoute == SentinelRoutes.NOW_PLAYING ||
            currentRoute == SentinelRoutes.HOME ||
            currentRoute == SentinelRoutes.FOLDERS ||
            currentRoute == SentinelRoutes.SETTINGS
        val showBottomDock = !isIntroScreen && !isPlayerOrLyrics && currentRoute != SentinelRoutes.SPECTROGRAM
        val showMiniPlayer = currentTrack != null && showBottomDock
        val showWelcomeTopBar = false

        val bottomBarReserve = when {
            showBottomDock && showMiniPlayer -> 150.dp
            showBottomDock -> 78.dp
            currentRoute == SentinelRoutes.SETTINGS -> 28.dp
            else -> 12.dp
        }

        Box(
            modifier = modifier
                .fillMaxSize()
                .background(
                    if (isObsidianScreen) Color(0xFF06080C)
                    else SentinelColors.DeepBackground
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (isIntroScreen || isObsidianScreen) Modifier
                        else Modifier.statusBarsPadding()
                    )
            ) {
                if (showWelcomeTopBar) {
                    AudiophileHomeTopBar(
                        isFolders = currentRoute == SentinelRoutes.FOLDERS,
                        dacName = attachedDac?.productName?.ifBlank { playbackState.dacName } ?: playbackState.dacName,
                        dacLocked = playbackState.dacLocked,
                        isScanning = dashboardState.scanProgress.isScanning,
                        hasNotificationDot = otaState is OtaUpdateState.UpdateAvailable || dashboardState.cueIssueCount > 0,
                        onOpenSettings = { switchPrimaryTab(navController, SentinelRoutes.SETTINGS) }
                    )
                } else if (currentRoute == SentinelRoutes.SPECTROGRAM) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IconButton(onClick = { popBackStackSafe(navController) }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back",
                                tint = SentinelColors.TextPrimary
                            )
                        }
                        Text(
                            text = "Spectral Analyzer",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = SentinelColors.TextPrimary
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = SentinelRoutes.SPLASH,
                        enterTransition = { fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) },
                        exitTransition = { fadeOut(spring(stiffness = Spring.StiffnessMediumLow)) }
                    ) {
                        composable(SentinelRoutes.SPLASH) {
                            SplashScreen(
                                onSplashFinished = {
                                    val dest = if (userSettings.onboardingCompleted) {
                                        SentinelRoutes.HOME
                                    } else {
                                        SentinelRoutes.ONBOARDING
                                    }
                                    navController.navigate(dest) {
                                        popUpTo(SentinelRoutes.SPLASH) { inclusive = true }
                                        launchSingleTop = true
                                    }
                                }
                            )
                        }

                        composable(SentinelRoutes.ONBOARDING) {
                            OnboardingScreen(
                                onCompleteOnboarding = {
                                    settingsVm.setOnboardingCompleted(true)
                                    navController.navigate(SentinelRoutes.HOME) {
                                        popUpTo(SentinelRoutes.ONBOARDING) { inclusive = true }
                                        launchSingleTop = true
                                    }
                                }
                            )
                        }

                        composable(SentinelRoutes.HOME) {
                            LibraryScreen(
                                viewModel = dashboardVm,
                                currentPlayingTrackId = currentTrack?.id,
                                isAudioPlaying = playbackState.isPlaying,
                                hasNotificationDot = otaState is OtaUpdateState.UpdateAvailable || dashboardState.cueIssueCount > 0,
                                bottomInsetPadding = bottomBarReserve,
                                onGoToFolders = { switchPrimaryTab(navController, SentinelRoutes.FOLDERS) },
                                onOpenSettings = { switchPrimaryTab(navController, SentinelRoutes.SETTINGS) },
                                onOpenNowPlaying = { navigateSafe(navController, SentinelRoutes.NOW_PLAYING) },
                                onOpenSpectrogram = { track -> openSpectrogramFor(track) },
                                onOpenDeepAudit = { showDeepAudit = true },
                                onEditTrackTags = { track -> batchTaggerTracks = listOf(track) },
                                onShowMessage = ::showMessage
                            )
                        }

                        composable(SentinelRoutes.FOLDERS) {
                            FoldersScreen(
                                viewModel = dashboardVm,
                                currentPlayingTrackId = currentTrack?.id,
                                bottomInsetPadding = bottomBarReserve,
                                onShowMessage = ::showMessage,
                                onOpenNowPlaying = { navigateSafe(navController, SentinelRoutes.NOW_PLAYING) },
                                onOpenSpectrogram = { track -> openSpectrogramFor(track) },
                                onOpenSettings = { switchPrimaryTab(navController, SentinelRoutes.SETTINGS) },
                                isAudioPlaying = playbackState.isPlaying,
                                onEditTrackTags = { track -> batchTaggerTracks = listOf(track) }
                            )
                        }

                        composable(SentinelRoutes.SETTINGS) {
                            SettingsScreen(
                                viewModel = settingsVm,
                                dacName = attachedDac?.productName?.ifBlank { playbackState.dacName }
                                    ?: playbackState.dacName,
                                dacLocked = playbackState.dacLocked,
                                attachedDac = attachedDac,
                                playbackState = playbackState,
                                cueIssueCount = dashboardState.cueIssueCount,
                                mountedRootsCount = dashboardState.scanRoots.size,
                                totalTracksCount = dashboardState.summary.totalTracks,
                                bottomInsetPadding = bottomBarReserve,
                                onBack = {
                                    if (!popBackStackSafe(navController)) {
                                        switchPrimaryTab(navController, SentinelRoutes.HOME)
                                    }
                                },
                                onOpenFolders = { switchPrimaryTab(navController, SentinelRoutes.FOLDERS) },
                                onRescanLibrary = {
                                    dashboardVm.rescanAllRoots()
                                    if (dashboardState.scanRoots.isNotEmpty()) {
                                        showMessage("Rescanning mounted audio folders...")
                                    }
                                },
                                onOpenSignalPath = { showSignalPathSheet = true },
                                onRequestUsbPermission = {
                                    playerVm.requestUsbDacPermission()
                                    showMessage("Requesting Exclusive USB DAC permission...")
                                },
                                onOpenDeepAudit = { showDeepAudit = true },
                                onOpenSpectrogramInspector = { openSpectrogramFor(null) },
                                onOpenCueTools = { showCueSheet = true },
                                onOpenMetadataFetcher = {
                                    val tracks = dashboardState.tracks
                                    if (tracks.isEmpty()) {
                                        showMessage("Add a music folder first to fetch metadata & cover art")
                                    } else {
                                        batchTaggerTracks = tracks
                                    }
                                },
                                onOpenRemoteLibrary = { showRemoteSheet = true },
                                onReplayOnboarding = {
                                    navigateSafe(navController, SentinelRoutes.ONBOARDING)
                                }
                            )
                        }

                        composable(SentinelRoutes.SPECTROGRAM) {
                            LaunchedEffect(currentTrack?.id, stagedTrackA?.id) {
                                if (stagedTrackA == null && currentTrack != null) {
                                    stagedTrackA = currentTrack
                                    spectrogramVm.loadTrackA(currentTrack!!, switchToSingleA = true)
                                }
                            }
                            SpectrogramScreen(
                                viewModel = spectrogramVm,
                                bottomInsetPadding = bottomBarReserve,
                                onSelectTrackForSlot = { isSlotB, track ->
                                    if (isSlotB) assignTrackB(track) else assignTrackA(track)
                                }
                            )
                        }

                        composable(
                            route = SentinelRoutes.NOW_PLAYING,
                            enterTransition = {
                                slideInVertically(
                                    animationSpec = spring<IntOffset>(
                                        dampingRatio = 0.82f,
                                        stiffness = 380f
                                    )
                                ) { fullHeight -> fullHeight } + fadeIn()
                            },
                            exitTransition = {
                                slideOutVertically(
                                    animationSpec = spring<IntOffset>(
                                        dampingRatio = 0.82f,
                                        stiffness = 380f
                                    )
                                ) { fullHeight -> fullHeight } + fadeOut()
                            },
                            popEnterTransition = {
                                slideInVertically(
                                    animationSpec = spring<IntOffset>(
                                        dampingRatio = 0.82f,
                                        stiffness = 380f
                                    )
                                ) { fullHeight -> fullHeight } + fadeIn()
                            },
                            popExitTransition = {
                                slideOutVertically(
                                    animationSpec = spring<IntOffset>(
                                        dampingRatio = 0.82f,
                                        stiffness = 380f
                                    )
                                ) { fullHeight -> fullHeight } + fadeOut()
                            }
                        ) {
                            NowPlayingScreen(
                                viewModel = playerVm,
                                onBack = { popBackStackSafe(navController) },
                                onOpenLyrics = { navigateSafe(navController, SentinelRoutes.LYRICS) },
                                onOpenSpectrogram = { track -> openSpectrogramFor(track) },
                                onOpenSignalPath = { showSignalPathSheet = true }
                            )
                        }

                        composable(SentinelRoutes.LYRICS) {
                            SyncedLyricsScreen(
                                viewModel = playerVm,
                                onBack = { popBackStackSafe(navController) },
                                onOpenSpectrogram = { track -> openSpectrogramFor(track) },
                                onFetchLyricsForTrack = { track -> batchTaggerTracks = listOf(track) }
                            )
                        }
                    }
                }
            }

            // Persistent Mini-Player + Bottom Navigation Dock
            if (showBottomDock) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AnimatedVisibility(
                        visible = showMiniPlayer,
                        enter = slideInVertically { it } + fadeIn(),
                        exit = slideOutVertically { it } + fadeOut()
                    ) {
                        currentTrack?.let { activeTrack ->
                            MiniPlayerBar(
                                currentTrack = activeTrack,
                                playbackState = playbackState,
                                positionFlow = playerVm.positionMs,
                                onTogglePlayPause = playerVm::togglePlayPause,
                                onSkipPrevious = playerVm::skipPrevious,
                                onSkipNext = playerVm::skipNext,
                                onExpand = { navigateSafe(navController, SentinelRoutes.NOW_PLAYING) }
                            )
                        }
                    }

                    AudiophileBottomNavDock(
                        currentRoute = currentRoute,
                        onSelectTab = { tab ->
                            switchPrimaryTab(navController, tab.route)
                        }
                    )
                }
            }

            // Translucent Hardware Volume HUD Pill (auto-hides after 2.0s)
            AnimatedVisibility(
                visible = isVolumeHudVisible && hardwareVolumeHud != null,
                enter = slideInVertically { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 12.dp, start = 20.dp, end = 20.dp)
            ) {
                hardwareVolumeHud?.let { hud ->
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color(0xE6121216),
                        border = BorderStroke(1.dp, Color(0x1FFFFFFF))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth(0.78f)
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = if (hud.volumePercent <= 0) {
                                            Icons.AutoMirrored.Rounded.VolumeOff
                                        } else {
                                            Icons.AutoMirrored.Rounded.VolumeUp
                                        },
                                        contentDescription = null,
                                        tint = Color(0xFF1ED760),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = hud.dacName.ifBlank { "Audio Output" },
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "%d%% (%.1f dB)",
                                        hud.volumePercent,
                                        hud.volumeDb
                                    ),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF1ED760),
                                    maxLines = 1
                                )
                            }
                            LinearProgressIndicator(
                                progress = { (hud.volumePercent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 4.dp)
                                    .clip(CircleShape),
                                color = Color(0xFF1ED760),
                                trackColor = Color.White.copy(alpha = 0.14f)
                            )
                        }
                    }
                }
            }

            // Floating Snackbar Host
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 12.dp, start = 16.dp, end = 16.dp)
            ) { data ->
                Snackbar(
                    containerColor = SentinelColors.SurfaceCardElevated,
                    contentColor = SentinelColors.TextPrimary,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = data.visuals.message,
                        style = SentinelTheme.telemetry.badge,
                        color = SentinelColors.TextPrimary
                    )
                }
            }
        }

        // Power-User Sheets (telemetry only collected while diagnostic modal is open)
        if (showSignalPathSheet) {
            val modalTelemetry by playerVm.telemetry.collectAsStateWithLifecycle()
            SignalPathModalSheet(
                telemetry = modalTelemetry,
                currentTrack = currentTrack,
                attachedDac = attachedDac,
                onRequestUsbPermission = playerVm::requestUsbDacPermission,
                onDismiss = { showSignalPathSheet = false }
            )
        }

        if (showDeepAudit) {
            DeepAuditDialog(
                dashboardVm = dashboardVm,
                currentPlayingTrackId = currentTrack?.id,
                stagedTrackAId = (stagedTrackA ?: abState.trackA)?.id,
                stagedTrackBId = (stagedTrackB ?: abState.trackB)?.id,
                onInspectSpectrogram = { track -> openSpectrogramFor(track) },
                onSetTrackA = ::assignTrackA,
                onSetTrackB = ::assignTrackB,
                onOpenAbCompare = ::openAbSpectrogram,
                onOpenCueForensics = { showCueSheet = true },
                onOpenRemoteLibrary = { showRemoteSheet = true },
                onOpenBatchTagger = { tracks -> batchTaggerTracks = tracks },
                onShowMessage = ::showMessage,
                onDismiss = { showDeepAudit = false }
            )
        }

        if (showCueSheet) {
            CueForensicsSheet(
                libraryRepository = container.libraryRepository,
                cueWorkflowController = container.cueWorkflowController,
                onShowMessage = ::showMessage,
                onDismiss = { showCueSheet = false }
            )
        }

        if (showRemoteSheet) {
            RemoteLibrarySheet(
                remoteLibraryController = container.remoteLibraryController,
                playbackCoordinator = container.playbackCoordinator,
                onShowMessage = ::showMessage,
                onDismiss = { showRemoteSheet = false }
            )
        }

        batchTaggerTracks?.let { tracksToTag ->
            BatchTaggerSheet(
                selectedTracks = tracksToTag,
                metadataEnrichmentController = container.metadataEnrichmentController,
                onShowMessage = ::showMessage,
                onDismiss = { batchTaggerTracks = null }
            )
        }

        val isOtaModalActive = otaState is OtaUpdateState.UpdateAvailable ||
            otaState is OtaUpdateState.Downloading ||
            otaState is OtaUpdateState.ReadyToInstall

        if (isOtaModalActive && !isIntroScreen) {
            OtaUpdateDialog(
                otaState = otaState,
                onDownloadAndInstall = settingsVm::downloadAndInstallUpdate,
                onTriggerInstall = settingsVm::triggerInstall,
                onDismiss = settingsVm::dismissOtaPrompt
            )
        } else if (!isIntroScreen && !isBatteryUnrestricted && !userSettings.batteryOptimizationPromptDismissed) {
            AlertDialog(
                onDismissRequest = settingsVm::markBatteryPromptDismissed,
                containerColor = SentinelColors.SurfaceCardElevated,
                title = {
                    Text(
                        text = "Background Playback Protection",
                        color = SentinelColors.TextPrimary
                    )
                },
                text = {
                    Text(
                        text = "Funtouch OS & Android battery savers may throttle CPU or pause USB DAC audio when you switch to other apps. Allow Unrestricted battery usage so bit-perfect audio stays crackle-free in the background.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelColors.TextSecondary
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            settingsVm.markBatteryPromptDismissed()
                            settingsVm.requestIgnoreBatteryOptimizations()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SentinelColors.BitPerfectEmerald,
                            contentColor = SentinelColors.DeepBackground
                        )
                    ) {
                        Text("Allow Unrestricted")
                    }
                },
                dismissButton = {
                    TextButton(onClick = settingsVm::markBatteryPromptDismissed) {
                        Text("Not Now", color = SentinelColors.TextSecondary)
                    }
                }
            )
        }

        if (!crashDialogText.isNullOrBlank()) {
            AlertDialog(
                onDismissRequest = container::dismissCrashDialog,
                containerColor = SentinelColors.SurfaceCardElevated,
                title = {
                    Text(
                        text = "Error Logged (crash_log.txt)",
                        color = SentinelColors.AlertCrimson
                    )
                },
                text = {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = crashDialogText.orEmpty(),
                            style = SentinelTheme.telemetry.micro,
                            color = SentinelColors.TextSecondary
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = container::dismissCrashDialog,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SentinelColors.BitPerfectEmerald,
                            contentColor = SentinelColors.DeepBackground
                        )
                    ) {
                        Text("Dismiss")
                    }
                }
            )
        }
    }
}

private fun NavHostController.isCurrentLifecycleResumed(): Boolean {
    return currentBackStackEntry?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
}

private fun navigateSafe(navController: NavHostController, route: String) {
    if (!navController.isCurrentLifecycleResumed()) return
    val current = navController.currentDestination?.route
    if (current == route) return
    runCatching {
        navController.navigate(route) {
            launchSingleTop = true
        }
    }
}

private fun switchPrimaryTab(navController: NavHostController, route: String) {
    if (!navController.isCurrentLifecycleResumed()) return
    val current = navController.currentDestination?.route
    if (current == route) return
    runCatching {
        navController.navigate(route) {
            popUpTo(SentinelRoutes.HOME) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }
}

private fun popBackStackSafe(navController: NavHostController): Boolean {
    if (!navController.isCurrentLifecycleResumed()) return false
    if (navController.previousBackStackEntry != null) {
        return runCatching { navController.popBackStack() }.getOrDefault(false)
    }
    return false
}

@Composable
private fun AudiophileHomeTopBar(
    isFolders: Boolean,
    dacName: String,
    dacLocked: Boolean,
    isScanning: Boolean,
    hasNotificationDot: Boolean,
    onOpenSettings: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(SentinelColors.LosslessBadgeFill)
                    .border(1.5.dp, SentinelColors.BitPerfectEmerald, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = SentinelColors.BitPerfectEmerald,
                    modifier = Modifier.size(20.dp)
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = if (isFolders) "Folders" else "Welcome!",
                    style = MaterialTheme.typography.titleLarge,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = SentinelColors.TextPrimary
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (dacLocked) dacName else "FLAC Sentinel Pro",
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isScanning) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(SentinelColors.BitPerfectEmerald)
                        )
                    }
                }
            }
        }

        Box {
            IconButton(onClick = onOpenSettings) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Settings",
                    tint = SentinelColors.TextPrimary
                )
            }
            if (hasNotificationDot) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 10.dp, end = 10.dp)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(SentinelColors.BitPerfectEmerald)
                )
            }
        }
    }
}

@Composable
private fun AudiophileBottomNavDock(
    currentRoute: String,
    onSelectTab: (PrimaryTab) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color(0xE6121216),
        border = BorderStroke(1.dp, Color(0x1FFFFFFF))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            PrimaryTab.entries.forEach { tab ->
                val selected = currentRoute == tab.route
                val itemColor = if (selected) Color(0xFF1ED760) else Color.White.copy(alpha = 0.55f)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (selected) Color.White.copy(alpha = 0.08f)
                            else Color.Transparent
                        )
                        .clickable { onSelectTab(tab) }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        tint = itemColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = tab.label,
                        style = SentinelTheme.telemetry.micro,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = itemColor,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
