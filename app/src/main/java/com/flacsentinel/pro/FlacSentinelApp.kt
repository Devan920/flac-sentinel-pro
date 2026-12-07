package com.flacsentinel.pro

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.util.Log
import android.widget.Toast
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.flacsentinel.pro.core.di.SentinelContainer
import com.flacsentinel.pro.core.jni.NativeAudioBridge
import com.flacsentinel.pro.data.local.FlacSentinelDatabase
import com.flacsentinel.pro.data.preferences.SentinelSettingsManager
import com.flacsentinel.pro.data.repository.SafLibraryRepository
import com.flacsentinel.pro.domain.AuditReportExporter
import com.flacsentinel.pro.domain.CueSheetManager
import com.flacsentinel.pro.domain.CueWorkflowController
import com.flacsentinel.pro.domain.LibraryRepository
import com.flacsentinel.pro.domain.MetadataEnrichmentController
import com.flacsentinel.pro.domain.MetadataEnrichmentManager
import com.flacsentinel.pro.domain.PlaybackCoordinator
import com.flacsentinel.pro.domain.RemoteLibraryController
import com.flacsentinel.pro.domain.RemoteLibraryManager
import com.flacsentinel.pro.domain.ReportExporter
import com.flacsentinel.pro.domain.SettingsController
import com.flacsentinel.pro.domain.UpdateController
import com.flacsentinel.pro.domain.UpdateManager
import com.flacsentinel.pro.service.SentinelPlaybackCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.system.exitProcess

class FlacSentinelApp : Application(), SentinelContainer, ImageLoaderFactory {

    override val appContext get() = this

    private val _crashDialogMessage = MutableStateFlow<String?>(null)
    override val crashDialogMessage: StateFlow<String?> = _crashDialogMessage.asStateFlow()

    override fun dismissCrashDialog() {
        _crashDialogMessage.value = null
    }

    override val database: FlacSentinelDatabase by lazy {
        FlacSentinelDatabase.create(this)
    }

    private val cueSheetManager: CueSheetManager by lazy {
        CueSheetManager(this, database)
    }

    override val cueWorkflowController: CueWorkflowController
        get() = cueSheetManager

    private val libraryRepositoryImpl: SafLibraryRepository by lazy {
        SafLibraryRepository(this, database, cueSheetManager)
    }

    override val libraryRepository: LibraryRepository
        get() = libraryRepositoryImpl

    override val metadataEnrichmentController: MetadataEnrichmentController by lazy {
        MetadataEnrichmentManager(this, database)
    }

    private val playbackCoordinatorImpl: SentinelPlaybackCoordinator by lazy {
        SentinelPlaybackCoordinator.getOrCreate(this, database)
    }

    override val playbackCoordinator: PlaybackCoordinator
        get() = playbackCoordinatorImpl

    override val settingsController: SettingsController by lazy {
        SentinelSettingsManager(
            context = this,
            onUsbExclusiveChanged = { enabled ->
                playbackCoordinatorImpl.setUsbExclusiveModeEnabled(enabled)
            },
            onStartupVolumeChanged = { pct ->
                playbackCoordinatorImpl.setDefaultStartupVolumePercent(pct)
            },
            onSampleRatePassthroughChanged = { enabled ->
                playbackCoordinatorImpl.setSampleRatePassthroughEnabled(enabled)
            },
            onMaxOutputSampleRateChanged = { rateHz ->
                playbackCoordinatorImpl.setMaxOutputSampleRateHz(rateHz)
            },
            onFloatPrecisionChanged = { enabled ->
                playbackCoordinatorImpl.setFloatPrecisionEnabled(enabled)
            },
            onGaplessChanged = { enabled ->
                playbackCoordinatorImpl.setGaplessPlaybackEnabled(enabled)
            },
            onReplayGainChanged = { enabled ->
                playbackCoordinatorImpl.setReplayGainEnabled(enabled)
            },
            onAutoVerifySpectralChanged = { enabled ->
                libraryRepositoryImpl.setAutoVerifySpectralIntegrity(enabled)
            },
            onIncludeLossyM4aChanged = { enabled ->
                libraryRepositoryImpl.setIncludeLossyM4a(enabled)
            }
        )
    }

    override val remoteLibraryController: RemoteLibraryController by lazy {
        RemoteLibraryManager(database)
    }

    override val reportExporter: ReportExporter by lazy {
        AuditReportExporter(this, database)
    }

    override val updateController: UpdateController by lazy {
        UpdateManager(this, settingsController)
    }

    @Volatile
    private var coilImageLoader: ImageLoader? = null

    private val appInitScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        installGlobalCrashHandler()
        // Move crash report lookup, native engine init, and Room/prefs warm-up strictly off Dispatchers.Main
        appInitScope.launch {
            loadPendingCrashReportIfAny()
            if (NativeAudioBridge.isNativeLoaded) {
                runCatching {
                    NativeAudioBridge.nativeInitAuditor(4)
                    NativeAudioBridge.nativeInitPlayer()
                }
            }
            settingsController
            runCatching {
                libraryRepositoryImpl.reauditCachedAlacTracksIfNeeded()
            }
        }
    }

    private fun loadPendingCrashReportIfAny() {
        runCatching {
            val marker = File(filesDir, PENDING_CRASH_FILE)
            if (marker.exists()) {
                val report = marker.readText().trim()
                marker.delete()
                if (report.isNotEmpty()) {
                    _crashDialogMessage.value = report
                }
            }
        }
    }

    private fun installGlobalCrashHandler() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val report = formatCrashReport(thread, throwable)
            Log.e(CRASH_TAG, report)
            runCatching {
                File(filesDir, CRASH_LOG_FILE).writeText(report)
            }

            val isMainThread = Looper.getMainLooper().thread === thread
            if (!isMainThread) {
                // Keep app open and show stack trace dialog + toast instead of closing
                _crashDialogMessage.value = report
                Handler(Looper.getMainLooper()).post {
                    runCatching {
                        Toast.makeText(
                            this,
                            "Error caught (${throwable.javaClass.simpleName}). Saved to crash_log.txt",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                return@setDefaultUncaughtExceptionHandler
            }

            // Main UI thread exception: persist report and display crash dialog instead of silent close
            runCatching {
                val toastThread = HandlerThread("FlacSentinelCrashToast").apply { start() }
                Handler(toastThread.looper).post {
                    runCatching {
                        Toast.makeText(
                            this,
                            "Error logged to crash_log.txt: ${throwable.message ?: throwable.javaClass.simpleName}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }

            val prefs = getSharedPreferences(CRASH_PREFS, MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val lastMainCrash = prefs.getLong(KEY_LAST_MAIN_CRASH_MS, 0L)
            val isTightLoop = (now - lastMainCrash) in 0L..4_000L
            prefs.edit().putLong(KEY_LAST_MAIN_CRASH_MS, now).commit()

            if (!isTightLoop) {
                runCatching {
                    File(filesDir, PENDING_CRASH_FILE).writeText(report)
                    val relaunchIntent = Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        putExtra(EXTRA_CRASH_REPORT, report)
                    }
                    startActivity(relaunchIntent)
                }
                Thread.sleep(250L)
                Process.killProcess(Process.myPid())
                exitProcess(10)
            } else {
                previousHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun formatCrashReport(thread: Thread, throwable: Throwable): String {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val stack = Log.getStackTraceString(throwable)
        return buildString {
            appendLine("=== FLAC Sentinel Pro Exception Report ===")
            appendLine("Time: $timestamp")
            appendLine("Thread: ${thread.name} (isMain=${Looper.getMainLooper().thread === thread})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Log file: ${File(filesDir, CRASH_LOG_FILE).absolutePath}")
            appendLine()
            append(stack)
        }
    }

    override fun newImageLoader(): ImageLoader {
        coilImageLoader?.let { return it }
        return synchronized(this) {
            coilImageLoader ?: ImageLoader.Builder(this)
                .memoryCache {
                    MemoryCache.Builder(this)
                        .maxSizePercent(0.12) // Keep artwork cache tight within 6 GB RAM envelope
                        .build()
                }
                .diskCache {
                    DiskCache.Builder()
                        .directory(File(cacheDir, "coil_art_cache"))
                        .maxSizeBytes(64L * 1024L * 1024L)
                        .build()
                }
                .allowRgb565(true)
                .respectCacheHeaders(false)
                .crossfade(150)
                .build()
                .also { coilImageLoader = it }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        libraryRepository.trimSpectrogramCache(level)
        val memCache = coilImageLoader?.memoryCache
        if (memCache != null) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
            ) {
                memCache.clear()
            } else {
                memCache.trimMemory(level)
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        libraryRepository.trimSpectrogramCache(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        coilImageLoader?.memoryCache?.clear()
    }

    companion object {
        private const val CRASH_TAG = "FlacSentinelCrash"
        private const val CRASH_LOG_FILE = "crash_log.txt"
        private const val PENDING_CRASH_FILE = "pending_crash_dialog.txt"
        private const val CRASH_PREFS = "sentinel_crash_guard"
        private const val KEY_LAST_MAIN_CRASH_MS = "last_main_crash_ms"
        const val EXTRA_CRASH_REPORT = "extra_crash_report"
    }
}
