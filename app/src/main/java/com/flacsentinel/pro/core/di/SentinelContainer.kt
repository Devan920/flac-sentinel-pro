package com.flacsentinel.pro.core.di

import android.content.Context
import com.flacsentinel.pro.data.local.FlacSentinelDatabase
import com.flacsentinel.pro.domain.CueWorkflowController
import com.flacsentinel.pro.domain.LibraryRepository
import com.flacsentinel.pro.domain.MetadataEnrichmentController
import com.flacsentinel.pro.domain.PlaybackCoordinator
import com.flacsentinel.pro.domain.RemoteLibraryController
import com.flacsentinel.pro.domain.ReportExporter
import com.flacsentinel.pro.domain.SettingsController
import com.flacsentinel.pro.domain.UpdateController
import kotlinx.coroutines.flow.StateFlow

/**
 * Dependency injection contract shared across Data/Domain services and Compose UI layers.
 * Implemented by [com.flacsentinel.pro.FlacSentinelApp].
 */
interface SentinelContainer {
    val appContext: Context
    val database: FlacSentinelDatabase
    val libraryRepository: LibraryRepository
    val cueWorkflowController: CueWorkflowController
    val metadataEnrichmentController: MetadataEnrichmentController
    val playbackCoordinator: PlaybackCoordinator
    val remoteLibraryController: RemoteLibraryController
    val reportExporter: ReportExporter
    val settingsController: SettingsController
    val updateController: UpdateController
    val crashDialogMessage: StateFlow<String?>
    fun dismissCrashDialog()
}
