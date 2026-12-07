package com.flacsentinel.pro.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.MediaStyleNotificationHelper
import com.flacsentinel.pro.R
import com.flacsentinel.pro.core.di.SentinelContainer
import com.flacsentinel.pro.core.jni.NativeAudioBridge
import com.flacsentinel.pro.core.model.AbComparisonState
import com.flacsentinel.pro.core.model.HardwareVolumeHudEvent
import com.flacsentinel.pro.core.model.PlaybackControlState
import com.flacsentinel.pro.core.model.PlaybackTelemetry
import com.flacsentinel.pro.core.model.PlaybackTier
import com.flacsentinel.pro.core.model.RemoteTrackItem
import com.flacsentinel.pro.core.model.RepeatMode
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.core.model.UsbDacInfo
import com.flacsentinel.pro.data.local.FlacSentinelDatabase
import com.flacsentinel.pro.domain.PlaybackCoordinator
import com.flacsentinel.pro.domain.RemoteLibraryManager
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dedicated Foreground Media3 [MediaSessionService] acting as FLAC Sentinel Pro's foreground playback
 * service: acquires `PARTIAL_WAKE_LOCK`, owns persistent `mediaPlayback` foreground notification,
 * and keeps Android lockscreen, notification controls, and CPU quota active during background app switches.
 */
@OptIn(UnstableApi::class)
class SentinelPlaybackService : MediaSessionService(), PlaybackCoordinator {

    private var mediaSession: MediaSession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notificationObserverJob: Job? = null
    private var artworkLoadJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var cachedArtworkUri: String = ""

    @Volatile
    private var cachedArtworkBitmap: Bitmap? = null

    private var noisyReceiverRegistered = false
    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                coordinator.pause()
            }
        }
    }

    private val coordinator: SentinelPlaybackCoordinator by lazy {
        val container = applicationContext as? SentinelContainer
        (container?.playbackCoordinator as? SentinelPlaybackCoordinator)
            ?: SentinelPlaybackCoordinator.getOrCreate(
                context = applicationContext,
                database = container?.database
            )
    }

    private val mediaSessionCallback = object : MediaSession.Callback {
        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            mediaButtonEvent: Intent
        ): Boolean {
            val keyEvent = IntentCompat.getParcelableExtra(
                mediaButtonEvent,
                Intent.EXTRA_KEY_EVENT,
                KeyEvent::class.java
            ) ?: return super.onMediaButtonEvent(session, controllerInfo, mediaButtonEvent)

            val code = keyEvent.keyCode
            val isSupportedMediaKey = code == KeyEvent.KEYCODE_HEADSETHOOK ||
                code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                code == KeyEvent.KEYCODE_MEDIA_NEXT ||
                code == KeyEvent.KEYCODE_MEDIA_PREVIOUS ||
                code == KeyEvent.KEYCODE_MEDIA_PLAY ||
                code == KeyEvent.KEYCODE_MEDIA_PAUSE ||
                code == KeyEvent.KEYCODE_MEDIA_STOP
            if (!isSupportedMediaKey) {
                return super.onMediaButtonEvent(session, controllerInfo, mediaButtonEvent)
            }

            if (keyEvent.action == KeyEvent.ACTION_DOWN) {
                coordinator.handleMediaButtonKeyEvent(code, keyEvent.repeatCount)
            }
            return true
        }
    }

    override fun onCreate() {
        super.onCreate()
        coordinator.ensureInitialized()
        ensurePlaybackNotificationChannel()

        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)?.apply {
            setReferenceCounted(false)
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val sessionActivity = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                100,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val builder = MediaSession.Builder(this, coordinator.media3Player)
            .setCallback(mediaSessionCallback)
        if (sessionActivity != null) {
            builder.setSessionActivity(sessionActivity)
        }
        mediaSession = builder.build()

        runCatching {
            ContextCompat.registerReceiver(
                this,
                becomingNoisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            noisyReceiverRegistered = true
        }

        startObservingPlaybackForForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        promoteToForegroundSafely()

        when (intent?.action) {
            ACTION_TOGGLE_PLAY_PAUSE -> coordinator.togglePlayPause()
            ACTION_NEXT -> coordinator.skipNext()
            ACTION_PREVIOUS -> coordinator.skipPrevious()
            ACTION_STOP -> {
                coordinator.pause()
                releaseWakeLockSafely()
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!coordinator.telemetry.value.isPlaying && !coordinator.isPlaybackActiveOrPending()) {
            releaseWakeLockSafely()
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (noisyReceiverRegistered) {
            runCatching { unregisterReceiver(becomingNoisyReceiver) }
            noisyReceiverRegistered = false
        }
        notificationObserverJob?.cancel()
        artworkLoadJob?.cancel()
        serviceScope.cancel()
        releaseWakeLockSafely()
        mediaSession?.run {
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    private fun startObservingPlaybackForForeground() {
        notificationObserverJob?.cancel()
        notificationObserverJob = serviceScope.launch {
            combine(
                coordinator.currentTrack,
                coordinator.playbackState,
                coordinator.attachedDac
            ) { track, st, dac ->
                ForegroundUiSnapshot(
                    trackId = track?.id ?: 0L,
                    title = track?.title ?: "FLAC Sentinel Pro",
                    artist = track?.artist ?: "Bit-Perfect Engine",
                    coverArtUri = track?.coverArtUri.orEmpty(),
                    isPlaying = st.isPlaying,
                    sampleRate = st.sampleRate.takeIf { it > 0 } ?: track?.sampleRate ?: 44100,
                    bitDepth = st.bitDepth.takeIf { it > 0 } ?: track?.bitDepth ?: 16,
                    tier = st.activeTier,
                    dacLocked = st.dacLocked,
                    dacName = dac?.productName?.takeIf { it.isNotBlank() } ?: st.dacName
                )
            }
                .distinctUntilChanged()
                .collect { snap ->
                    if (snap.isPlaying || coordinator.isPlaybackActiveOrPending()) {
                        acquireWakeLockSafely()
                        promoteToForegroundSafely()
                    } else {
                        releaseWakeLockSafely()
                        updateNotificationOnly()
                    }

                    if (snap.coverArtUri != cachedArtworkUri) {
                        loadArtworkAsync(snap.coverArtUri)
                    }
                }
        }
    }

    private fun acquireWakeLockSafely() {
        runCatching {
            val wl = wakeLock ?: return
            if (!wl.isHeld) {
                wl.acquire(4L * 60L * 60L * 1000L) // Safe 4-hour max timeout refreshed cleanly
            }
        }
    }

    private fun releaseWakeLockSafely() {
        runCatching {
            val wl = wakeLock ?: return
            if (wl.isHeld) {
                wl.release()
            }
        }
    }

    private fun ensurePlaybackNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val existing = nm.getNotificationChannel(PLAYBACK_CHANNEL_ID)
        if (existing == null) {
            val channel = NotificationChannel(
                PLAYBACK_CHANNEL_ID,
                "Bit-Perfect Audio Playback",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent media notification keeping USB DAC & lossless playback active in background"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun promoteToForegroundSafely() {
        ensurePlaybackNotificationChannel()
        val notification = buildPlaybackNotification()
        runCatching {
            startForeground(
                PLAYBACK_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        }.onFailure {
            updateNotificationOnly()
        }
    }

    private fun updateNotificationOnly() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (coordinator.currentTrack.value != null) {
            runCatching { nm.notify(PLAYBACK_NOTIFICATION_ID, buildPlaybackNotification()) }
        }
    }

    private fun loadArtworkAsync(uriStr: String) {
        artworkLoadJob?.cancel()
        if (uriStr.isBlank()) {
            cachedArtworkUri = ""
            cachedArtworkBitmap = null
            updateNotificationOnly()
            return
        }
        artworkLoadJob = serviceScope.launch(Dispatchers.IO) {
            val bmp = runCatching {
                val parsed = Uri.parse(uriStr)
                when (parsed.scheme) {
                    "file", null -> {
                        val file = File(parsed.path ?: uriStr)
                        if (file.exists()) decodeScaledBitmap(file) else null
                    }
                    else -> contentResolver.openInputStream(parsed)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                }
            }.getOrNull()
            cachedArtworkUri = uriStr
            cachedArtworkBitmap = bmp
            withContext(Dispatchers.Main.immediate) {
                updateNotificationOnly()
            }
        }
    }

    private fun decodeScaledBitmap(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sampleSize = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxDim / sampleSize > 512) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun buildPlaybackNotification(): Notification {
        val track = coordinator.currentTrack.value
        val tel = coordinator.telemetry.value
        val isPlaying = tel.isPlaying || coordinator.isPlaybackActiveOrPending()
        val sr = (tel.sampleRate.takeIf { it > 0 } ?: track?.sampleRate ?: 44100) / 1000.0
        val bps = tel.bitDepth.takeIf { it > 0 } ?: track?.bitDepth ?: 16
        val outputTag = when (tel.activeTier) {
            PlaybackTier.USB_UAC2_EXCLUSIVE -> "USB DAC"
            PlaybackTier.ANDROID_BIT_PERFECT_HAL -> "USB HAL"
            PlaybackTier.OBOE_EXCLUSIVE_FALLBACK -> "Oboe"
        }

        val subText = String.format(Locale.US, "%s • %d-bit / %.1f kHz", outputTag, bps, sr)
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPending = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                100,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val prevPending = serviceActionPendingIntent(ACTION_PREVIOUS, 201)
        val togglePending = serviceActionPendingIntent(ACTION_TOGGLE_PLAY_PAUSE, 202)
        val nextPending = serviceActionPendingIntent(ACTION_NEXT, 203)

        val builder = NotificationCompat.Builder(this, PLAYBACK_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(track?.title ?: "FLAC Sentinel Pro")
            .setContentText(track?.artist?.ifBlank { "Bit-Perfect Lossless" } ?: "Bit-Perfect Engine Active")
            .setSubText(subText)
            .setContentIntent(contentPending)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(isPlaying)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(android.R.drawable.ic_media_previous, "Previous", prevPending)
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "Pause" else "Play",
                togglePending
            )
            .addAction(android.R.drawable.ic_media_next, "Next", nextPending)

        val artwork = cachedArtworkBitmap
        if (artwork != null) {
            builder.setLargeIcon(artwork)
        }

        mediaSession?.let { session ->
            builder.setStyle(
                MediaStyleNotificationHelper.MediaStyle(session)
                    .setShowActionsInCompactView(0, 1, 2)
            )
        }

        return builder.build()
    }

    private fun serviceActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, SentinelPlaybackService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private data class ForegroundUiSnapshot(
        val trackId: Long,
        val title: String,
        val artist: String,
        val coverArtUri: String,
        val isPlaying: Boolean,
        val sampleRate: Int,
        val bitDepth: Int,
        val tier: PlaybackTier,
        val dacLocked: Boolean,
        val dacName: String
    )

    // ---- PlaybackCoordinator forwarding ----

    override val telemetry: StateFlow<PlaybackTelemetry> get() = coordinator.telemetry
    override val playbackState: StateFlow<PlaybackControlState> get() = coordinator.playbackState
    override val positionMs: StateFlow<Long> get() = coordinator.positionMs
    override val currentTrack: StateFlow<TrackUiModel?> get() = coordinator.currentTrack
    override val queue: StateFlow<List<TrackUiModel>> get() = coordinator.queue
    override val abState: StateFlow<AbComparisonState> get() = coordinator.abState
    override val attachedDac: StateFlow<UsbDacInfo?> get() = coordinator.attachedDac
    override val hardwareVolumeHud: StateFlow<HardwareVolumeHudEvent?> get() = coordinator.hardwareVolumeHud
    override val shuffleEnabled: StateFlow<Boolean> get() = coordinator.shuffleEnabled
    override val repeatMode: StateFlow<RepeatMode> get() = coordinator.repeatMode

    override suspend fun playTrack(track: TrackUiModel, queueTracks: List<TrackUiModel>) {
        coordinator.playTrack(track, queueTracks)
    }

    override suspend fun playNext(track: TrackUiModel) {
        coordinator.playNext(track)
    }

    override suspend fun playRemoteTrack(remoteTrack: RemoteTrackItem) {
        coordinator.playRemoteTrack(remoteTrack)
    }

    override fun togglePlayPause() = coordinator.togglePlayPause()
    override fun pause() = coordinator.pause()
    override fun play() = coordinator.play()
    override fun seekToMs(positionMs: Long) = coordinator.seekToMs(positionMs)
    override fun skipNext() = coordinator.skipNext()
    override fun skipPrevious() = coordinator.skipPrevious()
    override fun toggleShuffle() = coordinator.toggleShuffle()
    override fun cycleRepeatMode() = coordinator.cycleRepeatMode()
    override fun setHardwareVolumeDb(volumeDb: Float) = coordinator.setHardwareVolumeDb(volumeDb)
    override fun adjustUsbVolumeStep(deltaDb: Float): Boolean = coordinator.adjustUsbVolumeStep(deltaDb)

    override suspend fun loadAbComparison(
        trackA: TrackUiModel,
        trackB: TrackUiModel,
        lufsMatched: Boolean
    ) {
        coordinator.loadAbComparison(trackA, trackB, lufsMatched)
    }

    override fun toggleAbSlot() = coordinator.toggleAbSlot()
    override fun setLufsMatching(enabled: Boolean) = coordinator.setLufsMatching(enabled)
    override fun clearAbComparison() = coordinator.clearAbComparison()
    override fun requestUsbDacPermission() = coordinator.requestUsbDacPermission()
    override fun handleMediaButtonKeyEvent(keyCode: Int, repeatCount: Int): Boolean =
        coordinator.handleMediaButtonKeyEvent(keyCode, repeatCount)

    companion object {
        private const val PLAYBACK_CHANNEL_ID = "flac_sentinel_playback_channel"
        private const val PLAYBACK_NOTIFICATION_ID = 4102
        private const val WAKE_LOCK_TAG = "FlacSentinel::BitPerfectAudioLock"

        const val ACTION_START_FOREGROUND = "com.flacsentinel.pro.action.START_FOREGROUND"
        const val ACTION_TOGGLE_PLAY_PAUSE = "com.flacsentinel.pro.action.TOGGLE_PLAY_PAUSE"
        const val ACTION_NEXT = "com.flacsentinel.pro.action.NEXT"
        const val ACTION_PREVIOUS = "com.flacsentinel.pro.action.PREVIOUS"
        const val ACTION_STOP = "com.flacsentinel.pro.action.STOP"
    }
}

/**
 * Core [PlaybackCoordinator] owning the Media3 [SimpleBasePlayer], [BitPerfectAudioRouter],
 * gapless queueing, LUFS-matched A/B comparator, remote streaming bridge, and
 * zero-allocation 120 Hz telemetry polling loop.
 */
class SentinelPlaybackCoordinator(
    context: Context,
    private val database: FlacSentinelDatabase? = null,
    private val remoteLibraryManager: RemoteLibraryManager? = database?.let { RemoteLibraryManager(it) },
    val audioRouter: BitPerfectAudioRouter = BitPerfectAudioRouter(context.applicationContext)
) : PlaybackCoordinator {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val playbackMutex = Mutex()
    private val initialized = AtomicBoolean(false)

    private val _telemetry = MutableStateFlow(PlaybackTelemetry())
    override val telemetry: StateFlow<PlaybackTelemetry> = _telemetry.asStateFlow()

    private val _playbackState = MutableStateFlow(PlaybackControlState())
    override val playbackState: StateFlow<PlaybackControlState> = _playbackState.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    override val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _currentTrack = MutableStateFlow<TrackUiModel?>(null)
    override val currentTrack: StateFlow<TrackUiModel?> = _currentTrack.asStateFlow()

    private val _queue = MutableStateFlow<List<TrackUiModel>>(emptyList())
    override val queue: StateFlow<List<TrackUiModel>> = _queue.asStateFlow()

    private val _abState = MutableStateFlow(AbComparisonState())
    override val abState: StateFlow<AbComparisonState> = _abState.asStateFlow()

    override val attachedDac: StateFlow<UsbDacInfo?> = audioRouter.attachedDac

    private val _hardwareVolumeHud = MutableStateFlow<HardwareVolumeHudEvent?>(null)
    override val hardwareVolumeHud: StateFlow<HardwareVolumeHudEvent?> = _hardwareVolumeHud.asStateFlow()

    private val _shuffleEnabled = MutableStateFlow(false)
    override val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled.asStateFlow()

    private val _repeatMode = MutableStateFlow(RepeatMode.OFF)
    override val repeatMode: StateFlow<RepeatMode> = _repeatMode.asStateFlow()

    private var skipTrackJob: Job? = null
    private val hudEventSeq = java.util.concurrent.atomic.AtomicLong(0L)

    // Pre-allocated zero-alloc telemetry buffers for 120 Hz JNI polling
    private val pollInts = IntArray(16)
    private val pollLongs = LongArray(6)
    private val pollFloats = FloatArray(6)
    private val pollFft512 = FloatArray(512)
    private val fftPool = Array(4) { FloatArray(512) }
    private var fftPoolCursor = 0

    @Volatile
    private var currentQueueIndex = -1

    @Volatile
    private var gaplessQueuedTrack: TrackUiModel? = null

    @Volatile
    private var gaplessQueuedIndex: Int = -1

    @Volatile
    private var lastObservedGaplessSeq: Long = 0L

    @Volatile
    private var lastObservedNaturalEofSeq: Long = 0L

    @Volatile
    private var pendingHookClicks: Int = 0
    private val hookClickLock = Any()
    private val flushHookClicksRunnable = Runnable {
        val clicks = synchronized(hookClickLock) {
            val c = pendingHookClicks
            pendingHookClicks = 0
            c
        }
        dispatchMultiClickHookAction(clicks)
    }

    @Volatile
    private var cachedAvrcpArtUriKey: String = ""

    @Volatile
    private var cachedAvrcpArtBytes: ByteArray? = null

    @Volatile
    private var userWantsPlayback = false

    @Volatile
    private var pausedByTransientAudioFocusLoss = false

    @Volatile
    private var hasAudioFocus = false

    @Volatile
    private var gaplessPlaybackEnabled = true

    @Volatile
    private var replayGainEnabled = false

    @Volatile
    private var activeRemoteStreamJob: Job? = null

    private val audioManager: AudioManager? = appContext.getSystemService(AudioManager::class.java)

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                pausedByTransientAudioFocusLoss = false
                pauseInternal(abandonFocus = true, clearTransientFlag = true)
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasAudioFocus = false
                if (_telemetry.value.isPlaying || userWantsPlayback) {
                    pausedByTransientAudioFocusLoss = true
                    pauseInternal(abandonFocus = false, clearTransientFlag = false)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Keep bit-perfect stream intact on brief notification chimes
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                if (pausedByTransientAudioFocusLoss) {
                    pausedByTransientAudioFocusLoss = false
                    play()
                }
            }
        }
    }

    private val audioFocusRequest: AudioFocusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener(audioFocusChangeListener, mainHandler)
            .build()
    }

    fun isPlaybackActiveOrPending(): Boolean = userWantsPlayback

    private fun requestMusicAudioFocus(): Boolean {
        val am = audioManager ?: return true
        if (hasAudioFocus) return true
        val res = runCatching { am.requestAudioFocus(audioFocusRequest) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val grantedOrDelayed = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
            res == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        hasAudioFocus = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return grantedOrDelayed
    }

    private fun abandonMusicAudioFocus() {
        val am = audioManager ?: return
        runCatching { am.abandonAudioFocusRequest(audioFocusRequest) }
        hasAudioFocus = false
    }

    @Volatile
    private var cachedDacName = "Internal Audio (Oboe Exclusive)"

    @Volatile
    private var cachedDacTierKey = -1

    @Volatile
    private var cachedDacLockedKey = false

    private var telemetryPollJob: Job? = null

    internal val media3Player: SentinelSimplePlayer by lazy {
        SentinelSimplePlayer()
    }

    init {
        ensureInitialized()
    }

    internal fun ensureInitialized() {
        if (initialized.compareAndSet(false, true)) {
            if (NativeAudioBridge.isNativeLoaded) {
                runCatching { NativeAudioBridge.nativeInitPlayer() }
            }
            audioRouter.startMonitoring()
            startTelemetryPollingLoop()
            scope.launch {
                audioRouter.attachedDac.collect {
                    refreshDacNameCache()
                }
            }
        }
    }

    override suspend fun playTrack(track: TrackUiModel, queueTracks: List<TrackUiModel>) {
        ensureInitialized()
        skipTrackJob?.cancel()
        skipTrackJob = null

        val effectiveQueue = if (queueTracks.isEmpty()) listOf(track) else queueTracks
        val targetIndex = effectiveQueue.indexOfFirst {
            it.id == track.id && it.documentUri == track.documentUri
        }.let { if (it >= 0) it else 0 }

        playbackMutex.withLock {
            activeRemoteStreamJob?.cancel()
            activeRemoteStreamJob = null
            _abState.value = AbComparisonState()
            _queue.value = effectiveQueue
            currentQueueIndex = targetIndex
            val targetTrack = effectiveQueue[targetIndex]
            emitCurrentTrackSynchronouslyLocked(targetTrack)
            gaplessQueuedTrack = null
            gaplessQueuedIndex = -1
            syncNativeSequenceBaselines()

            val rgDb = computeReplayGainDb(targetTrack)
            val useSingleAtomicPlay =
                targetTrack.startSample == 0L && targetTrack.endSample <= 0L && rgDb == 0f
            val loaded = loadLocalTrackIntoNative(
                track = targetTrack,
                isSlotB = false,
                overrideGainDb = rgDb,
                autoPlayWholeTrack = useSingleAtomicPlay
            )
            if (loaded && requestMusicAudioFocus()) {
                userWantsPlayback = true
                pausedByTransientAudioFocusLoss = false
                if (!useSingleAtomicPlay && NativeAudioBridge.isNativeLoaded) {
                    runCatching { NativeAudioBridge.nativePlay() }
                }
                startMediaServiceSafely()
                queueNextGaplessTrackLocked(targetIndex)
            } else {
                if (loaded && NativeAudioBridge.isNativeLoaded) {
                    runCatching { NativeAudioBridge.nativePause() }
                }
                userWantsPlayback = false
            }
            invalidateMedia3State()
        }
    }

    override suspend fun playNext(track: TrackUiModel) {
        ensureInitialized()
        if (_queue.value.isEmpty() || _currentTrack.value == null || currentQueueIndex < 0) {
            playTrack(track, listOf(track))
            return
        }
        playbackMutex.withLock {
            val mutable = _queue.value.toMutableList()
            val insertAt = (currentQueueIndex + 1).coerceIn(0, mutable.size)
            mutable.add(insertAt, track)
            _queue.value = mutable
            queueNextGaplessTrackLocked(currentQueueIndex)
            invalidateMedia3State()
        }
    }

    override suspend fun playRemoteTrack(remoteTrack: RemoteTrackItem) {
        ensureInitialized()
        startForegroundMediaService()

        val syntheticTrack = TrackUiModel(
            id = -(remoteTrack.id.hashCode().toLong().let { if (it == 0L) 1L else kotlin.math.abs(it) }),
            documentUri = remoteTrack.streamUrl,
            relativePath = remoteTrack.streamUrl,
            fileName = "${remoteTrack.title}.flac",
            fileSizeBytes = remoteTrack.fileSizeBytes,
            title = remoteTrack.title,
            artist = remoteTrack.artist,
            album = remoteTrack.album,
            albumArtist = remoteTrack.artist,
            trackNumber = 1,
            totalTracks = 1,
            discNumber = 1,
            year = "",
            genre = "",
            catalogNumber = "",
            label = "",
            country = "",
            coverArtUri = remoteTrack.coverUrl,
            lrcLyrics = "",
            sampleRate = remoteTrack.sampleRate,
            bitDepth = remoteTrack.bitDepth,
            channels = 2,
            bitrateKbps = remoteTrack.bitrateKbps,
            durationMs = remoteTrack.durationMs,
            totalSamples = (remoteTrack.durationMs * remoteTrack.sampleRate) / 1000L,
            startSample = 0L,
            endSample = 0L,
            isCueVirtualTrack = false,
            streaminfoMd5 = "",
            computedMd5 = "",
            md5Match = false,
            crcErrorCount = 0,
            rollOffHz = 0f,
            ultrasonicNoiseFloorDb = -120f,
            integratedLufs = -14f,
            truePeakDbtp = 0f,
            drScore = 0,
            verdict = com.flacsentinel.pro.core.model.AuditVerdict.PENDING,
            chromaprint = "",
            musicBrainzReleaseId = "",
            acoustId = ""
        )

        val remoteMgr = resolveRemoteManager() ?: return
        playbackMutex.withLock {
            activeRemoteStreamJob?.cancel()
            _abState.value = AbComparisonState()
            _queue.value = listOf(syntheticTrack)
            currentQueueIndex = 0
            _currentTrack.value = syntheticTrack
            gaplessQueuedTrack = null
            userWantsPlayback = true

            audioRouter.configureBitPerfectOutput(remoteTrack.sampleRate, remoteTrack.bitDepth)
            invalidateMedia3State()

            val streamJob = scope.launch {
                remoteMgr.streamRemoteTrackToNative(
                    remoteTrack = remoteTrack,
                    lufsNormalizeGainDb = 0f,
                    shouldContinue = { isActive && userWantsPlayback }
                )
            }
            activeRemoteStreamJob = streamJob
            if (requestMusicAudioFocus()) {
                pausedByTransientAudioFocusLoss = false
                startMediaServiceSafely()
                if (NativeAudioBridge.isNativeLoaded) {
                    runCatching { NativeAudioBridge.nativePlay() }
                }
            }
        }
    }

    override fun togglePlayPause() {
        if (_telemetry.value.isPlaying) {
            pause()
        } else {
            play()
        }
    }

    override fun pause() {
        pauseInternal(abandonFocus = true, clearTransientFlag = true)
    }

    private fun pauseInternal(abandonFocus: Boolean, clearTransientFlag: Boolean) {
        userWantsPlayback = false
        if (clearTransientFlag) {
            pausedByTransientAudioFocusLoss = false
        }
        if (NativeAudioBridge.isNativeLoaded) {
            runCatching { NativeAudioBridge.nativePause() }
        }
        if (abandonFocus) {
            abandonMusicAudioFocus()
        }
        invalidateMedia3State()
    }

    override fun play() {
        ensureInitialized()
        if (_currentTrack.value == null) return
        if (!requestMusicAudioFocus()) return
        userWantsPlayback = true
        pausedByTransientAudioFocusLoss = false
        startMediaServiceSafely()
        if (NativeAudioBridge.isNativeLoaded) {
            runCatching { NativeAudioBridge.nativePlay() }
        }
        invalidateMedia3State()
    }

    override fun seekToMs(positionMs: Long) {
        val track = _currentTrack.value ?: return
        val sr = track.sampleRate.takeIf { it > 0 } ?: _telemetry.value.sampleRate.coerceAtLeast(44100)
        val clampedMs = positionMs.coerceAtLeast(0L)
        _positionMs.value = clampedMs
        // Native C++ seekToSample expects track-relative sample frame (C++ adds slot.startSample internally)
        val relativeTargetSample = (clampedMs * sr.toLong()) / 1000L
        if (NativeAudioBridge.isNativeLoaded) {
            runCatching { NativeAudioBridge.nativeSeekToSample(relativeTargetSample) }
        }
        invalidateMedia3State()
    }

    override fun skipNext() {
        val q = _queue.value
        val nextIdx = resolveNextQueueIndex(
            queueSize = q.size,
            currentIndex = currentQueueIndex,
            shuffleEnabled = _shuffleEnabled.value,
            repeatMode = _repeatMode.value,
            isNaturalCompletion = false
        )
        if (nextIdx in q.indices) {
            skipTrackJob?.cancel()
            skipTrackJob = scope.launch(Dispatchers.IO) {
                runCatching { playTrackAtIndex(nextIdx) }
            }
        }
    }

    override fun skipPrevious() {
        val posMs = _telemetry.value.positionMs
        if (posMs > 3000L) {
            seekToMs(0L)
            return
        }
        val q = _queue.value
        val prevIdx = resolvePreviousQueueIndex(
            queueSize = q.size,
            currentIndex = currentQueueIndex,
            repeatMode = _repeatMode.value
        )
        if (prevIdx in q.indices) {
            skipTrackJob?.cancel()
            skipTrackJob = scope.launch(Dispatchers.IO) {
                runCatching { playTrackAtIndex(prevIdx) }
            }
        } else {
            seekToMs(0L)
        }
    }

    override fun toggleShuffle() {
        _shuffleEnabled.value = !_shuffleEnabled.value
        gaplessQueuedTrack = null
        invalidateMedia3State()
    }

    override fun cycleRepeatMode() {
        _repeatMode.value = when (_repeatMode.value) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        gaplessQueuedTrack = null
        invalidateMedia3State()
    }

    override fun setHardwareVolumeDb(volumeDb: Float) {
        audioRouter.setMusicStreamVolumeRatio(volumeDb)
    }

    override fun adjustUsbVolumeStep(deltaDb: Float): Boolean {
        val updated = audioRouter.adjustMusicStreamVolumeForHud(deltaDb) ?: return false
        val (pct, db) = updated
        val outputName = audioRouter.attachedDac.value?.productName?.takeIf { it.isNotBlank() }
            ?: _telemetry.value.dacName.ifBlank { "Audio Output" }
        _hardwareVolumeHud.value = HardwareVolumeHudEvent(
            eventId = hudEventSeq.incrementAndGet(),
            volumeDb = db,
            dacName = outputName,
            volumePercent = pct
        )
        return true
    }

    fun setUsbExclusiveModeEnabled(enabled: Boolean) {
        audioRouter.setUsbBitPerfectModeEnabled(enabled)
    }

    fun setDefaultStartupVolumePercent(percent: Int) {
        audioRouter.setDefaultStartupVolumePercent(percent)
    }

    fun setSampleRatePassthroughEnabled(enabled: Boolean) {
        audioRouter.setSampleRatePassthroughEnabled(enabled)
    }

    fun setMaxOutputSampleRateHz(sampleRateHz: Int) {
        audioRouter.setMaxOutputSampleRateHz(sampleRateHz)
    }

    fun setFloatPrecisionEnabled(enabled: Boolean) {
        audioRouter.setFloatPrecisionEnabled(enabled)
    }

    fun setGaplessPlaybackEnabled(enabled: Boolean) {
        gaplessPlaybackEnabled = enabled
        if (!enabled) {
            gaplessQueuedTrack = null
        }
    }

    fun setReplayGainEnabled(enabled: Boolean) {
        replayGainEnabled = enabled
    }

    private fun computeReplayGainDb(track: TrackUiModel): Float {
        if (!replayGainEnabled) return 0f
        val lufs = track.integratedLufs
        return if (lufs.isFinite() && lufs < 0f) {
            (-16f - lufs).coerceIn(-12f, 6f)
        } else {
            0f
        }
    }

    override suspend fun loadAbComparison(
        trackA: TrackUiModel,
        trackB: TrackUiModel,
        lufsMatched: Boolean
    ) {
        ensureInitialized()
        startForegroundMediaService()

        val lufsA = trackA.integratedLufs.takeIf { it.isFinite() && it < 0f } ?: -14f
        val lufsB = trackB.integratedLufs.takeIf { it.isFinite() && it < 0f } ?: -14f
        val targetLufs = minOf(lufsA, lufsB)
        val gainADb = (targetLufs - lufsA).coerceIn(-24f, 6f)
        val gainBDb = (targetLufs - lufsB).coerceIn(-24f, 6f)

        playbackMutex.withLock {
            activeRemoteStreamJob?.cancel()
            activeRemoteStreamJob = null
            gaplessQueuedTrack = null

            val state = AbComparisonState(
                trackA = trackA,
                trackB = trackB,
                activeIsB = false,
                lufsMatched = lufsMatched,
                targetLufs = targetLufs,
                gainADb = gainADb,
                gainBDb = gainBDb
            )
            _abState.value = state
            _queue.value = listOf(trackA, trackB)
            currentQueueIndex = 0
            _currentTrack.value = trackA

            val effectiveGainA = if (lufsMatched) gainADb else 0f
            val effectiveGainB = if (lufsMatched) gainBDb else 0f

            val okA = loadLocalTrackIntoNative(trackA, isSlotB = false, overrideGainDb = effectiveGainA)
            val okB = loadLocalTrackIntoNative(trackB, isSlotB = true, overrideGainDb = effectiveGainB)
            if (okA && okB && NativeAudioBridge.isNativeLoaded) {
                runCatching {
                    NativeAudioBridge.nativeSetActiveAbSlot(useSlotB = false, targetGainDb = effectiveGainA)
                    userWantsPlayback = true
                    NativeAudioBridge.nativePlay()
                }
            } else if (okA && NativeAudioBridge.isNativeLoaded) {
                runCatching {
                    userWantsPlayback = true
                    NativeAudioBridge.nativePlay()
                }
            }
            invalidateMedia3State()
        }
    }

    override fun toggleAbSlot() {
        val current = _abState.value
        val trackA = current.trackA ?: return
        val trackB = current.trackB ?: return
        val nextIsB = !current.activeIsB
        val targetGainDb = if (current.lufsMatched) {
            if (nextIsB) current.gainBDb else current.gainADb
        } else {
            0f
        }

        if (NativeAudioBridge.isNativeLoaded) {
            runCatching {
                NativeAudioBridge.nativeSetActiveAbSlot(useSlotB = nextIsB, targetGainDb = targetGainDb)
            }
        }
        _abState.value = current.copy(activeIsB = nextIsB)
        _currentTrack.value = if (nextIsB) trackB else trackA
        currentQueueIndex = if (nextIsB) 1 else 0
        invalidateMedia3State()
    }

    override fun setLufsMatching(enabled: Boolean) {
        val current = _abState.value
        val updated = current.copy(lufsMatched = enabled)
        _abState.value = updated
        if (NativeAudioBridge.isNativeLoaded && updated.trackA != null) {
            val activeGain = if (enabled) {
                if (updated.activeIsB) updated.gainBDb else updated.gainADb
            } else {
                0f
            }
            runCatching {
                NativeAudioBridge.nativeSetActiveAbSlot(updated.activeIsB, activeGain)
            }
        }
    }

    override fun clearAbComparison() {
        _abState.value = AbComparisonState()
    }

    override fun requestUsbDacPermission() {
        audioRouter.requestUsbDacPermission(forceReprompt = true)
    }

    override fun handleMediaButtonKeyEvent(keyCode: Int, repeatCount: Int): Boolean {
        if (repeatCount > 0) return false
        ensureInitialized()
        return when (keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                val fireTripleNow = synchronized(hookClickLock) {
                    pendingHookClicks += 1
                    mainHandler.removeCallbacks(flushHookClicksRunnable)
                    if (pendingHookClicks >= 3) {
                        pendingHookClicks = 0
                        true
                    } else {
                        mainHandler.postDelayed(flushHookClicksRunnable, MULTI_CLICK_WINDOW_MS)
                        false
                    }
                }
                if (fireTripleNow) {
                    dispatchMultiClickHookAction(3)
                }
                true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                clearPendingHookClicks()
                skipNext()
                true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                clearPendingHookClicks()
                skipPrevious()
                true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                clearPendingHookClicks()
                play()
                true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                clearPendingHookClicks()
                pause()
                true
            }
            KeyEvent.KEYCODE_MEDIA_STOP -> {
                clearPendingHookClicks()
                userWantsPlayback = false
                pausedByTransientAudioFocusLoss = false
                abandonMusicAudioFocus()
                if (NativeAudioBridge.isNativeLoaded) {
                    runCatching { NativeAudioBridge.nativeStop() }
                }
                _positionMs.value = 0L
                invalidateMedia3State()
                true
            }
            else -> false
        }
    }

    private fun clearPendingHookClicks() {
        synchronized(hookClickLock) {
            pendingHookClicks = 0
            mainHandler.removeCallbacks(flushHookClicksRunnable)
        }
    }

    private fun dispatchMultiClickHookAction(clicks: Int) {
        when (resolveMediaClickCountAction(clicks)) {
            MediaHookClickAction.TOGGLE_PLAY_PAUSE -> togglePlayPause()
            MediaHookClickAction.SKIP_NEXT -> skipNext()
            MediaHookClickAction.SKIP_PREVIOUS -> skipPrevious()
            MediaHookClickAction.NONE -> Unit
        }
    }

    private fun emitCurrentTrackSynchronouslyLocked(target: TrackUiModel) {
        _currentTrack.value = target
        _positionMs.value = 0L
        _playbackState.value = _playbackState.value.copy(
            durationMs = target.durationMs.coerceAtLeast(0L),
            totalSamples = target.totalSamples.coerceAtLeast(0L),
            sampleRate = target.sampleRate.takeIf { it > 0 } ?: _playbackState.value.sampleRate,
            bitDepth = target.bitDepth.takeIf { it > 0 } ?: _playbackState.value.bitDepth,
            channels = target.channels.takeIf { it > 0 } ?: _playbackState.value.channels,
            bitrateKbps = target.bitrateKbps,
            sourceMd5Verified = target.md5Match
        )
        preloadAvrcpArtworkAsync(target.coverArtUri)
    }

    private fun syncNativeSequenceBaselines() {
        if (!NativeAudioBridge.isNativeLoaded) return
        val ints = IntArray(16)
        val longs = LongArray(6)
        val floats = FloatArray(6)
        if (runCatching { NativeAudioBridge.nativePollPlaybackTelemetry(ints, longs, floats, FloatArray(512)) }.getOrDefault(false)) {
            lastObservedGaplessSeq = longs[4]
            lastObservedNaturalEofSeq = longs[5]
        }
    }

    private fun preloadAvrcpArtworkAsync(coverUri: String) {
        if (coverUri.isBlank()) {
            cachedAvrcpArtUriKey = ""
            cachedAvrcpArtBytes = null
            return
        }
        if (coverUri == cachedAvrcpArtUriKey && cachedAvrcpArtBytes != null) return
        scope.launch(Dispatchers.IO) {
            val bytes = runCatching {
                val parsed = Uri.parse(coverUri)
                when (parsed.scheme) {
                    "file", null -> {
                        val file = File(parsed.path ?: coverUri)
                        if (file.exists() && file.length() <= 1024L * 1024L) file.readBytes() else null
                    }
                    else -> appContext.contentResolver.openInputStream(parsed)?.use { it.readBytes() }
                }
            }.getOrNull()
            cachedAvrcpArtUriKey = coverUri
            cachedAvrcpArtBytes = bytes
            invalidateMedia3State()
        }
    }

    private suspend fun playTrackAtIndex(index: Int) {
        val q = _queue.value
        if (index !in q.indices) return
        val target = q[index]
        playbackMutex.withLock {
            activeRemoteStreamJob?.cancel()
            activeRemoteStreamJob = null
            currentQueueIndex = index
            emitCurrentTrackSynchronouslyLocked(target)
            gaplessQueuedTrack = null
            gaplessQueuedIndex = -1
            syncNativeSequenceBaselines()

            val rgDb = computeReplayGainDb(target)
            val useSingleAtomicPlay = target.startSample == 0L && target.endSample <= 0L && rgDb == 0f
            if (loadLocalTrackIntoNative(
                    target,
                    isSlotB = false,
                    overrideGainDb = rgDb,
                    autoPlayWholeTrack = useSingleAtomicPlay
                ) &&
                requestMusicAudioFocus()
            ) {
                userWantsPlayback = true
                pausedByTransientAudioFocusLoss = false
                if (!useSingleAtomicPlay && NativeAudioBridge.isNativeLoaded) {
                    runCatching { NativeAudioBridge.nativePlay() }
                }
                startMediaServiceSafely()
                queueNextGaplessTrackLocked(index)
            }
            invalidateMedia3State()
        }
    }

    private suspend fun loadLocalTrackIntoNative(
        track: TrackUiModel,
        isSlotB: Boolean,
        overrideGainDb: Float = 0f,
        autoPlayWholeTrack: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        if (!NativeAudioBridge.isNativeLoaded) return@withContext false
        audioRouter.configureBitPerfectOutput(track.sampleRate, track.bitDepth)

        val cleanUri = Uri.parse(track.documentUri.substringBefore('#'))
        try {
            appContext.contentResolver.openFileDescriptor(cleanUri, "r")?.use { pfd ->
                val rawFd = pfd.detachFd()
                runCatching {
                    if (autoPlayWholeTrack && !isSlotB && overrideGainDb == 0f) {
                        NativeAudioBridge.nativeLoadAndPlay(rawFd)
                    } else {
                        NativeAudioBridge.nativeLoadTrackFd(
                            fd = rawFd,
                            startSample = track.startSample,
                            endSample = track.endSample,
                            lufsNormalizeGainDb = overrideGainDb,
                            isSlotB = isSlotB
                        )
                    }
                }.getOrDefault(false)
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    private fun queueNextGaplessTrackLocked(currentIdx: Int) {
        if (!NativeAudioBridge.isNativeLoaded) return
        if (!gaplessPlaybackEnabled || _shuffleEnabled.value || _repeatMode.value == RepeatMode.ONE) {
            gaplessQueuedTrack = null
            gaplessQueuedIndex = -1
            return
        }
        val q = _queue.value
        val nextIdx = resolveNextQueueIndex(
            queueSize = q.size,
            currentIndex = currentIdx,
            shuffleEnabled = false,
            repeatMode = _repeatMode.value,
            isNaturalCompletion = true
        )
        if (nextIdx !in q.indices) {
            gaplessQueuedTrack = null
            gaplessQueuedIndex = -1
            return
        }
        val nextTrack = q[nextIdx]
        val cleanUri = Uri.parse(nextTrack.documentUri.substringBefore('#'))
        val queued = try {
            appContext.contentResolver.openFileDescriptor(cleanUri, "r")?.use { pfd ->
                NativeAudioBridge.nativeQueueGaplessNextFd(
                    fd = pfd.detachFd(),
                    startSample = nextTrack.startSample,
                    endSample = nextTrack.endSample,
                    lufsNormalizeGainDb = computeReplayGainDb(nextTrack)
                )
            } ?: false
        } catch (_: Exception) {
            false
        }
        if (queued) {
            gaplessQueuedTrack = nextTrack
            gaplessQueuedIndex = nextIdx
        } else {
            gaplessQueuedTrack = null
            gaplessQueuedIndex = -1
        }
    }

    private fun startTelemetryPollingLoop() {
        if (telemetryPollJob?.isActive == true) return
        telemetryPollJob = scope.launch {
            var lastPlaying = false
            var lastPositionMs = -1L
            var lastTierIdx = -1
            var lastDacLocked = false
            var lastSlotB = false
            var lastOboeExclusive = false
            var lastOboeFmt = -1
            var lastOboeSr = -1
            var lastHalBitPerfect = false
            var lastMixerSummary = ""
            var lastUsbGranted = false
            var lastControlState: PlaybackControlState? = null

            while (isActive) {
                val polled = if (NativeAudioBridge.isNativeLoaded) {
                    runCatching {
                        NativeAudioBridge.nativePollPlaybackTelemetry(
                            pollInts,
                            pollLongs,
                            pollFloats,
                            pollFft512
                        )
                    }.getOrDefault(false)
                } else {
                    false
                }

                if (polled) {
                    val isPlaying = pollInts[0] != 0
                    val sampleRate = pollInts[1].takeIf { it > 0 } ?: 44100
                    val bitDepth = pollInts[2].takeIf { it > 0 } ?: 16
                    val channels = pollInts[3].takeIf { it > 0 } ?: 2
                    val bitrateKbps = pollInts[4]
                    val tierIdx = pollInts[5]
                    val dacLocked = pollInts[6] != 0
                    val hwVolSupported = pollInts[7] != 0
                    val md5Verified = pollInts[8] != 0
                    val slotB = pollInts[9] != 0
                    val dspBypassed = pollInts[10] != 0
                    val oboeExclusive = pollInts[11] != 0
                    val oboeFormatCode = pollInts[12]
                    val oboeSampleRate = pollInts[13]
                    val oboeFramesPerBurst = pollInts[14]
                    val halMixerBitPerfect = pollInts[15] != 0
                    val mixerSummary = audioRouter.activeMixerSummary.value

                    val posMs = pollLongs[0]
                    val durMs = pollLongs[1]
                    val posSamples = pollLongs[2]
                    val totalSamples = pollLongs[3]
                    val gaplessSeq = pollLongs[4]
                    val naturalEofSeq = pollLongs[5]

                    // 1. Deterministic C++ gapless transition sync (zero sample-count guesswork!)
                    if (gaplessSeq > lastObservedGaplessSeq) {
                        lastObservedGaplessSeq = gaplessSeq
                        val promotedIndex = gaplessQueuedIndex
                        val promotedTrack = gaplessQueuedTrack
                        scope.launch {
                            playbackMutex.withLock {
                                val q = _queue.value
                                val resolvedIdx = when {
                                    promotedIndex in q.indices -> promotedIndex
                                    else -> resolveNextQueueIndex(
                                        queueSize = q.size,
                                        currentIndex = currentQueueIndex,
                                        shuffleEnabled = false,
                                        repeatMode = _repeatMode.value,
                                        isNaturalCompletion = true
                                    )
                                }
                                if (resolvedIdx in q.indices) {
                                    currentQueueIndex = resolvedIdx
                                    val newTrack = promotedTrack ?: q[resolvedIdx]
                                    emitCurrentTrackSynchronouslyLocked(newTrack)
                                    gaplessQueuedTrack = null
                                    gaplessQueuedIndex = -1
                                    queueNextGaplessTrackLocked(resolvedIdx)
                                    invalidateMedia3State()
                                }
                            }
                        }
                    } else if (naturalEofSeq > lastObservedNaturalEofSeq) {
                        // 2. Deterministic natural EOF without gapless queue (Shuffle, Repeat ONE, format change, or end of queue)
                        lastObservedNaturalEofSeq = naturalEofSeq
                        if (userWantsPlayback) {
                            val nextIdx = resolveNextQueueIndex(
                                queueSize = _queue.value.size,
                                currentIndex = currentQueueIndex,
                                shuffleEnabled = _shuffleEnabled.value,
                                repeatMode = _repeatMode.value,
                                isNaturalCompletion = true
                            )
                            if (nextIdx in _queue.value.indices) {
                                skipTrackJob?.cancel()
                                skipTrackJob = scope.launch(Dispatchers.IO) {
                                    runCatching { playTrackAtIndex(nextIdx) }
                                }
                            } else {
                                userWantsPlayback = false
                                invalidateMedia3State()
                            }
                        }
                    }

                    if (tierIdx != cachedDacTierKey || dacLocked != cachedDacLockedKey) {
                        cachedDacTierKey = tierIdx
                        cachedDacLockedKey = dacLocked
                        refreshDacNameCache()
                    }

                    val dacReadyNow = audioRouter.attachedDac.value
                    val usbGranted = dacReadyNow?.let { it.isAttached && it.hasPermission && it.isExclusiveClaimed } == true

                    val shouldEmit = isPlaying ||
                        lastPlaying ||
                        posMs != lastPositionMs ||
                        tierIdx != lastTierIdx ||
                        dacLocked != lastDacLocked ||
                        slotB != lastSlotB ||
                        oboeExclusive != lastOboeExclusive ||
                        oboeFormatCode != lastOboeFmt ||
                        oboeSampleRate != lastOboeSr ||
                        halMixerBitPerfect != lastHalBitPerfect ||
                        mixerSummary != lastMixerSummary ||
                        usbGranted != lastUsbGranted

                    if (shouldEmit) {
                        val tier = when (tierIdx) {
                            0 -> PlaybackTier.USB_UAC2_EXCLUSIVE
                            1 -> PlaybackTier.ANDROID_BIT_PERFECT_HAL
                            else -> PlaybackTier.OBOE_EXCLUSIVE_FALLBACK
                        }
                        val dstFft = fftPool[fftPoolCursor and 3]
                        fftPoolCursor++
                        System.arraycopy(pollFft512, 0, dstFft, 0, 512)

                        _telemetry.value = PlaybackTelemetry(
                            isPlaying = isPlaying,
                            positionMs = posMs,
                            durationMs = durMs,
                            positionSamples = posSamples,
                            totalSamples = totalSamples,
                            sampleRate = sampleRate,
                            bitDepth = bitDepth,
                            channels = channels,
                            bitrateKbps = bitrateKbps,
                            activeTier = tier,
                            dacName = cachedDacName,
                            dacLocked = dacLocked,
                            bufferHealthPct = pollFloats[0],
                            truePeakLeftDbtp = pollFloats[1],
                            truePeakRightDbtp = pollFloats[2],
                            hardwareVolumeSupported = hwVolSupported,
                            hardwareVolumeDb = pollFloats[3],
                            lufsNormalizeGainDb = pollFloats[4],
                            sourceMd5Verified = md5Verified,
                            activeSlotIsB = slotB,
                            dspBypassed = dspBypassed,
                            oboeExclusive = oboeExclusive,
                            oboeFormatCode = oboeFormatCode,
                            oboeSampleRate = oboeSampleRate,
                            oboeFramesPerBurst = oboeFramesPerBurst,
                            halMixerBitPerfect = halMixerBitPerfect,
                            halActiveMixerSummary = mixerSummary,
                            usbPermissionGranted = usbGranted,
                            fftBins512 = dstFft
                        )

                        if (_positionMs.value != posMs) {
                            _positionMs.value = posMs
                        }

                        val nextControlState = PlaybackControlState(
                            isPlaying = isPlaying,
                            durationMs = durMs,
                            totalSamples = totalSamples,
                            sampleRate = sampleRate,
                            bitDepth = bitDepth,
                            channels = channels,
                            bitrateKbps = bitrateKbps,
                            activeTier = tier,
                            dacName = cachedDacName,
                            dacLocked = dacLocked,
                            hardwareVolumeSupported = hwVolSupported,
                            lufsNormalizeGainDb = pollFloats[4],
                            sourceMd5Verified = md5Verified,
                            activeSlotIsB = slotB,
                            dspBypassed = dspBypassed,
                            oboeExclusive = oboeExclusive,
                            oboeFormatCode = oboeFormatCode,
                            oboeSampleRate = oboeSampleRate,
                            oboeFramesPerBurst = oboeFramesPerBurst,
                            halMixerBitPerfect = halMixerBitPerfect,
                            halActiveMixerSummary = mixerSummary,
                            usbPermissionGranted = usbGranted
                        )
                        if (nextControlState != lastControlState) {
                            _playbackState.value = nextControlState
                            lastControlState = nextControlState
                        }

                        if (isPlaying != lastPlaying) {
                            invalidateMedia3State()
                        }

                        lastPlaying = isPlaying
                        lastPositionMs = posMs
                        lastTierIdx = tierIdx
                        lastDacLocked = dacLocked
                        lastSlotB = slotB
                        lastOboeExclusive = oboeExclusive
                        lastOboeFmt = oboeFormatCode
                        lastOboeSr = oboeSampleRate
                        lastHalBitPerfect = halMixerBitPerfect
                        lastMixerSummary = mixerSummary
                        lastUsbGranted = usbGranted
                    }

                    delay(if (isPlaying) ACTIVE_POLL_INTERVAL_MS else PAUSED_POLL_INTERVAL_MS)
                } else {
                    delay(PAUSED_POLL_INTERVAL_MS)
                }
            }
        }
    }

    private fun refreshDacNameCache() {
        val nativeName = if (NativeAudioBridge.isNativeLoaded) {
            runCatching { NativeAudioBridge.nativeGetAttachedDacName() }.getOrDefault("")
        } else {
            ""
        }
        val usbName = audioRouter.attachedDac.value?.productName.orEmpty()
        cachedDacName = nativeName.ifBlank {
            usbName.ifBlank { "Internal Audio (Oboe Exclusive)" }
        }
    }

    private fun startForegroundMediaService() {
        startMediaServiceSafely()
    }

    private fun startMediaServiceSafely() {
        val intent = Intent(appContext, SentinelPlaybackService::class.java).apply {
            action = SentinelPlaybackService.ACTION_START_FOREGROUND
        }
        // SentinelPlaybackService.onStartCommand calls startForeground(PLAYBACK_NOTIFICATION_ID, ..., mediaPlayback)
        // synchronously, guaranteeing active foreground CPU quota when switching away to other apps.
        runCatching {
            ContextCompat.startForegroundService(appContext, intent)
        }.onFailure {
            runCatching { appContext.startService(intent) }
        }
    }

    private fun resolveRemoteManager(): RemoteLibraryManager? {
        remoteLibraryManager?.let { return it }
        val container = appContext as? SentinelContainer ?: return null
        return (container.remoteLibraryController as? RemoteLibraryManager)
            ?: RemoteLibraryManager(container.database)
    }

    private fun invalidateMedia3State() {
        mainHandler.post {
            media3Player.triggerInvalidateState()
        }
    }

    private fun resolveShareableArtworkUri(coverArtUri: String): Uri? {
        if (coverArtUri.isBlank()) return null
        val parsed = runCatching { Uri.parse(coverArtUri) }.getOrNull() ?: return null
        if (parsed.scheme == "file" || parsed.scheme == null) {
            val file = File(parsed.path ?: coverArtUri)
            if (file.exists()) {
                return runCatching {
                    FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
                }.getOrNull()
            }
        }
        return parsed
    }

    internal inner class SentinelSimplePlayer : SimpleBasePlayer(Looper.getMainLooper()) {

        fun triggerInvalidateState() {
            invalidateState()
        }

        override fun getState(): State {
            val q = _queue.value
            val currentIdx = currentQueueIndex
            val telem = _telemetry.value

            val playlist = q.mapIndexed { idx, track ->
                val artworkUri = resolveShareableArtworkUri(track.coverArtUri)
                val isCurrent = (idx == currentIdx)
                val artBytes = if (isCurrent && track.coverArtUri == cachedAvrcpArtUriKey) {
                    cachedAvrcpArtBytes
                } else {
                    null
                }
                val mediaMeta = MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album)
                    .setAlbumArtist(track.albumArtist.ifBlank { track.artist })
                    .setTrackNumber(track.trackNumber.takeIf { it > 0 })
                    .setTotalTrackCount(track.totalTracks.takeIf { it > 0 })
                    .apply {
                        if (artworkUri != null) setArtworkUri(artworkUri)
                        if (artBytes != null) {
                            setArtworkData(artBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                        }
                    }
                    .build()

                val mediaItem = MediaItem.Builder()
                    .setMediaId(track.id.toString())
                    .setUri(track.documentUri)
                    .setMediaMetadata(mediaMeta)
                    .build()

                MediaItemData.Builder("${track.id}_${track.documentUri}_$idx")
                    .setMediaItem(mediaItem)
                    .setMediaMetadata(mediaMeta)
                    .setDurationUs(track.durationMs.coerceAtLeast(0L) * 1000L)
                    .setIsSeekable(track.durationMs > 0L)
                    .build()
            }

            val commands = Player.Commands.Builder()
                .addAll(
                    Player.COMMAND_PLAY_PAUSE,
                    Player.COMMAND_PREPARE,
                    Player.COMMAND_STOP,
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                    Player.COMMAND_SET_REPEAT_MODE,
                    Player.COMMAND_SET_SHUFFLE_MODE,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_METADATA,
                    Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_AUDIO_ATTRIBUTES
                )
                .build()

            val playbackState = when {
                playlist.isEmpty() -> Player.STATE_IDLE
                else -> Player.STATE_READY
            }

            val mappedRepeatMode = when (_repeatMode.value) {
                RepeatMode.OFF -> Player.REPEAT_MODE_OFF
                RepeatMode.ALL -> Player.REPEAT_MODE_ALL
                RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            }

            val builder = State.Builder()
                .setAvailableCommands(commands)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setRepeatMode(mappedRepeatMode)
                .setShuffleModeEnabled(_shuffleEnabled.value)
                .setPlayWhenReady(
                    telem.isPlaying || userWantsPlayback,
                    Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
                )
                .setPlaybackState(playbackState)
                .setContentPositionMs(PositionSupplier { _positionMs.value })

            if (playlist.isNotEmpty()) {
                val validIndex = currentIdx.coerceIn(0, playlist.lastIndex)
                builder.setPlaylist(playlist)
                builder.setCurrentMediaItemIndex(validIndex)
            } else {
                builder.setPlaylist(emptyList())
                builder.setCurrentMediaItemIndex(C.INDEX_UNSET)
            }

            return builder.build()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            if (playWhenReady) {
                play()
            } else {
                pause()
            }
            return immediateVoidFuture()
        }

        override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
            val mapped = when (repeatMode) {
                Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                else -> RepeatMode.OFF
            }
            if (_repeatMode.value != mapped) {
                _repeatMode.value = mapped
                gaplessQueuedTrack = null
                gaplessQueuedIndex = -1
                invalidateState()
            }
            return immediateVoidFuture()
        }

        override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
            if (_shuffleEnabled.value != shuffleModeEnabled) {
                _shuffleEnabled.value = shuffleModeEnabled
                gaplessQueuedTrack = null
                gaplessQueuedIndex = -1
                invalidateState()
            }
            return immediateVoidFuture()
        }

        override fun handlePrepare(): ListenableFuture<*> = immediateVoidFuture()

        override fun handleStop(): ListenableFuture<*> {
            userWantsPlayback = false
            pausedByTransientAudioFocusLoss = false
            abandonMusicAudioFocus()
            if (NativeAudioBridge.isNativeLoaded) {
                runCatching { NativeAudioBridge.nativeStop() }
            }
            _positionMs.value = 0L
            invalidateState()
            return immediateVoidFuture()
        }

        override fun handleSeek(
            mediaItemIndex: Int,
            positionMs: Long,
            seekCommand: Int
        ): ListenableFuture<*> {
            when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> skipNext()

                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> skipPrevious()

                else -> {
                    val q = _queue.value
                    if (mediaItemIndex != currentQueueIndex && mediaItemIndex in q.indices) {
                        skipTrackJob?.cancel()
                        skipTrackJob = scope.launch(Dispatchers.IO) {
                            runCatching { playTrackAtIndex(mediaItemIndex) }
                        }
                    } else if (positionMs != C.TIME_UNSET) {
                        seekToMs(positionMs)
                    }
                }
            }
            return immediateVoidFuture()
        }

        override fun handleSetMediaItems(
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<*> = immediateVoidFuture()

        override fun handleRelease(): ListenableFuture<*> = immediateVoidFuture()
    }

    private fun immediateVoidFuture(): ListenableFuture<Void?> = CompletedVoidFuture

    private object CompletedVoidFuture : ListenableFuture<Void?> {
        override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false
        override fun isCancelled(): Boolean = false
        override fun isDone(): Boolean = true
        override fun get(): Void? = null
        override fun get(timeout: Long, unit: TimeUnit): Void? = null
        override fun addListener(listener: Runnable, executor: Executor) {
            executor.execute(listener)
        }
    }

    companion object {
        private const val ACTIVE_POLL_INTERVAL_MS = 200L // 5 Hz position updates to eliminate UI recomposition storm
        private const val PAUSED_POLL_INTERVAL_MS = 250L // 4 Hz while paused
        private const val MULTI_CLICK_WINDOW_MS = 320L

        enum class MediaHookClickAction {
            NONE,
            TOGGLE_PLAY_PAUSE,
            SKIP_NEXT,
            SKIP_PREVIOUS
        }

        internal fun resolveMediaClickCountAction(clicks: Int): MediaHookClickAction = when {
            clicks <= 0 -> MediaHookClickAction.NONE
            clicks == 1 -> MediaHookClickAction.TOGGLE_PLAY_PAUSE
            clicks == 2 -> MediaHookClickAction.SKIP_NEXT
            else -> MediaHookClickAction.SKIP_PREVIOUS
        }

        internal fun resolveNextQueueIndex(
            queueSize: Int,
            currentIndex: Int,
            shuffleEnabled: Boolean,
            repeatMode: RepeatMode,
            isNaturalCompletion: Boolean,
            randomPick: (bound: Int) -> Int = { bound -> kotlin.random.Random.nextInt(bound) }
        ): Int {
            if (queueSize <= 0) return -1
            val safeCurrent = currentIndex.coerceIn(0, queueSize - 1)
            if (isNaturalCompletion && repeatMode == RepeatMode.ONE) {
                return safeCurrent
            }
            if (shuffleEnabled && queueSize > 1) {
                val pick = randomPick(queueSize - 1).coerceIn(0, queueSize - 2)
                return if (pick >= safeCurrent) pick + 1 else pick
            }
            val next = safeCurrent + 1
            return when {
                next < queueSize -> next
                repeatMode == RepeatMode.ALL -> 0
                else -> -1
            }
        }

        internal fun resolvePreviousQueueIndex(
            queueSize: Int,
            currentIndex: Int,
            repeatMode: RepeatMode
        ): Int {
            if (queueSize <= 0) return -1
            val safeCurrent = currentIndex.coerceIn(0, queueSize - 1)
            val prev = safeCurrent - 1
            return when {
                prev >= 0 -> prev
                repeatMode == RepeatMode.ALL -> queueSize - 1
                else -> -1
            }
        }

        @Volatile
        private var sharedInstance: SentinelPlaybackCoordinator? = null

        fun getOrCreate(
            context: Context,
            database: FlacSentinelDatabase? = null
        ): SentinelPlaybackCoordinator {
            sharedInstance?.let { return it }
            return synchronized(this) {
                sharedInstance ?: SentinelPlaybackCoordinator(
                    context = context.applicationContext,
                    database = database
                ).also { sharedInstance = it }
            }
        }
    }
}
