package com.flacsentinel.pro.service

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Debug
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.flacsentinel.pro.R
import com.flacsentinel.pro.core.di.SentinelContainer
import com.flacsentinel.pro.core.model.ScanProgress
import com.flacsentinel.pro.data.repository.SafLibraryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground `dataSync` service keeping SAF / USB-OTG incremental scanning resilient
 * in the background while enforcing thermal and memory backpressure (< 220 MB PSS).
 */
class LibraryScanService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var monitorJob: Job? = null
    private var pressureJob: Job? = null
    private var scanJob: Job? = null
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null

    @Volatile
    private var currentThermalStatus: Int = PowerManager.THERMAL_STATUS_NONE

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        registerThermalWatcher()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val initialNotification = buildNotification(
            ScanProgress(isScanning = true, currentFileName = "Preparing forensic library scan...")
        )
        try {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } catch (_: Exception) {
            // Android 14+ background/permission guard: continue gracefully or stop without crashing
            stopSelf()
            return START_NOT_STICKY
        }

        startPressureMonitorIfNeeded()
        startProgressObserverIfNeeded()

        val action = intent?.action ?: ACTION_MONITOR_ONLY
        val repo = resolveRepository()

        when (action) {
            ACTION_SCAN_ROOT -> {
                val treeUriStr = intent?.getStringExtra(EXTRA_TREE_URI)
                if (!treeUriStr.isNullOrBlank() && repo != null && scanJob?.isActive != true) {
                    scanJob = serviceScope.launch {
                        repo.rescanRoot(Uri.parse(treeUriStr))
                    }
                }
            }
            ACTION_SCAN_ALL -> {
                if (repo != null && scanJob?.isActive != true) {
                    scanJob = serviceScope.launch {
                        repo.rescanAllRoots()
                    }
                }
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        unregisterThermalWatcher()
        resolveSafRepository()?.updateBackpressure(
            maxConcurrency = 4,
            cooldownMs = 0L,
            throttledReason = null
        )
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startProgressObserverIfNeeded() {
        if (monitorJob?.isActive == true) return
        val repo = resolveRepository() ?: return
        val nm = getSystemService(NotificationManager::class.java)

        monitorJob = serviceScope.launch {
            var sawActiveScan = false
            val startedAtMs = System.currentTimeMillis()
            repo.scanProgress.collect { progress ->
                if (progress.isScanning) {
                    sawActiveScan = true
                    nm?.notify(NOTIFICATION_ID, buildNotification(progress))
                } else {
                    if (sawActiveScan || System.currentTimeMillis() - startedAtMs > 2500L) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun startPressureMonitorIfNeeded() {
        if (pressureJob?.isActive == true) return
        pressureJob = serviceScope.launch(Dispatchers.Default) {
            while (isActive) {
                evaluateAndApplyBackpressure()
                delay(500L)
            }
        }
    }

    private fun evaluateAndApplyBackpressure() {
        val safRepo = resolveSafRepository() ?: return
        val powerManager = getSystemService(PowerManager::class.java)
        val thermalStatus = maxOf(
            currentThermalStatus,
            powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        )

        val memInfo = ActivityManager.MemoryInfo()
        getSystemService(ActivityManager::class.java)?.getMemoryInfo(memInfo)

        val debugMem = Debug.MemoryInfo()
        Debug.getMemoryInfo(debugMem)
        val pssMb = debugMem.totalPss / 1024L

        var maxConcurrency = 4
        var cooldownMs = 0L
        var reason: String? = null

        when {
            thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> {
                maxConcurrency = 1
                cooldownMs = 450L
                reason = "Thermal throttling (${thermalStatusLabel(thermalStatus)})"
            }
            thermalStatus == PowerManager.THERMAL_STATUS_MODERATE -> {
                maxConcurrency = 2
                cooldownMs = 120L
                reason = "Moderate thermal load"
            }
        }

        when {
            memInfo.lowMemory || pssMb >= HARD_PSS_LIMIT_MB || memInfo.availMem < LOW_AVAIL_MEM_BYTES -> {
                maxConcurrency = 1
                cooldownMs = maxOf(cooldownMs, 650L)
                reason = "Memory pressure (${pssMb} MB PSS)"
                safRepo.trimSpectrogramCache(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            }
            pssMb >= SOFT_PSS_LIMIT_MB -> {
                maxConcurrency = minOf(maxConcurrency, 2)
                cooldownMs = maxOf(cooldownMs, 200L)
                if (reason == null) {
                    reason = "Memory guard (${pssMb} MB PSS)"
                }
                safRepo.trimSpectrogramCache(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            }
        }

        safRepo.updateBackpressure(
            maxConcurrency = maxConcurrency,
            cooldownMs = cooldownMs,
            throttledReason = reason
        )
    }

    private fun registerThermalWatcher() {
        val powerManager = getSystemService(PowerManager::class.java) ?: return
        currentThermalStatus = powerManager.currentThermalStatus
        val listener = PowerManager.OnThermalStatusChangedListener { status ->
            currentThermalStatus = status
            evaluateAndApplyBackpressure()
        }
        thermalListener = listener
        runCatching {
            powerManager.addThermalStatusListener(mainExecutor, listener)
        }
    }

    private fun unregisterThermalWatcher() {
        val listener = thermalListener ?: return
        val powerManager = getSystemService(PowerManager::class.java) ?: return
        runCatching {
            powerManager.removeThermalStatusListener(listener)
        }
        thermalListener = null
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val existing = nm.getNotificationChannel(SCAN_CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            SCAN_CHANNEL_ID,
            getString(R.string.scan_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Incremental SAF & USB-OTG FLAC integrity auditing progress"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(progress: ScanProgress): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val total = progress.totalDiscovered
        val scanned = progress.scannedCount.coerceAtMost(maxOf(total, 1))
        val title = if (total > 0) {
            "Auditing FLAC Library ($scanned/$total)"
        } else {
            "Scanning FLAC Library..."
        }
        val subText = buildString {
            if (progress.throttledReason != null) {
                append(progress.throttledReason)
                if (progress.currentFileName.isNotBlank()) append(" • ")
            }
            if (progress.currentFileName.isNotBlank()) {
                append(progress.currentFileName)
            } else if (progress.skippedCachedCount > 0) {
                append("${progress.skippedCachedCount} cached skipped")
            }
        }.ifBlank { "Scanning SAF & USB-OTG storage" }

        return NotificationCompat.Builder(this, SCAN_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(subText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(total.coerceAtLeast(0), scanned.coerceAtLeast(0), total <= 0)
            .apply { if (contentIntent != null) setContentIntent(contentIntent) }
            .build()
    }

    private fun resolveRepository() =
        (applicationContext as? SentinelContainer)?.libraryRepository

    private fun resolveSafRepository(): SafLibraryRepository? =
        resolveRepository() as? SafLibraryRepository

    private fun thermalStatusLabel(status: Int): String = when (status) {
        PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
        PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
        else -> "MODERATE"
    }

    companion object {
        private const val SCAN_CHANNEL_ID = "library_scan_channel"
        private const val NOTIFICATION_ID = 2001
        private const val SOFT_PSS_LIMIT_MB = 175L
        private const val HARD_PSS_LIMIT_MB = 200L
        private const val LOW_AVAIL_MEM_BYTES = 128L * 1024L * 1024L

        const val ACTION_MONITOR_ONLY = "com.flacsentinel.pro.action.MONITOR_SCAN"
        const val ACTION_SCAN_ROOT = "com.flacsentinel.pro.action.SCAN_ROOT"
        const val ACTION_SCAN_ALL = "com.flacsentinel.pro.action.SCAN_ALL"
        const val EXTRA_TREE_URI = "extra_tree_uri"

        fun startMonitor(context: Context) {
            val intent = Intent(context, LibraryScanService::class.java).apply {
                action = ACTION_MONITOR_ONLY
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun startScanRoot(context: Context, treeUri: Uri) {
            val intent = Intent(context, LibraryScanService::class.java).apply {
                action = ACTION_SCAN_ROOT
                putExtra(EXTRA_TREE_URI, treeUri.toString())
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun startScanAll(context: Context) {
            val intent = Intent(context, LibraryScanService::class.java).apply {
                action = ACTION_SCAN_ALL
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}
