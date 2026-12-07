package com.flacsentinel.pro.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.flacsentinel.pro.core.di.SentinelContainer
import com.flacsentinel.pro.core.model.OtaReleaseInfo
import com.flacsentinel.pro.core.model.OtaUpdateState
import com.flacsentinel.pro.core.model.UserSettingsState
import com.flacsentinel.pro.data.preferences.SentinelSettingsManager
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class SettingsViewModel(
    container: SentinelContainer
) : ViewModel() {

    private val appContext = container.appContext
    private val settingsController = container.settingsController
    private val updateController = container.updateController

    val settings: StateFlow<UserSettingsState> = settingsController.settings
    val otaState: StateFlow<OtaUpdateState> = updateController.state

    fun setUsbExclusiveModeEnabled(enabled: Boolean) {
        settingsController.setUsbExclusiveModeEnabled(enabled)
    }

    fun setSampleRatePassthroughEnabled(enabled: Boolean) {
        settingsController.setSampleRatePassthroughEnabled(enabled)
    }

    fun setMaxOutputSampleRateHz(sampleRateHz: Int) {
        settingsController.setMaxOutputSampleRateHz(sampleRateHz)
    }

    fun setFloatPrecisionEnabled(enabled: Boolean) {
        settingsController.setFloatPrecisionEnabled(enabled)
    }

    fun setGaplessPlaybackEnabled(enabled: Boolean) {
        settingsController.setGaplessPlaybackEnabled(enabled)
    }

    fun setReplayGainEnabled(enabled: Boolean) {
        settingsController.setReplayGainEnabled(enabled)
    }

    fun setKeepScreenOnEnabled(enabled: Boolean) {
        settingsController.setKeepScreenOnEnabled(enabled)
    }

    fun setAutoVerifySpectralIntegrity(enabled: Boolean) {
        settingsController.setAutoVerifySpectralIntegrity(enabled)
    }

    fun setDefaultStartupVolumePercent(percent: Int) {
        settingsController.setDefaultStartupVolumePercent(percent)
    }

    fun setOtaRepository(owner: String, repo: String) {
        settingsController.setOtaRepository(owner, repo)
    }

    fun checkForUpdates(silent: Boolean = false) {
        viewModelScope.launch {
            updateController.checkForUpdates(silent = silent)
        }
    }

    fun downloadAndInstallUpdate(release: OtaReleaseInfo) {
        viewModelScope.launch {
            updateController.downloadAndInstallUpdate(release)
        }
    }

    fun triggerInstall(apkPath: String) {
        updateController.triggerInstall(apkPath)
    }

    fun dismissOtaPrompt() {
        updateController.dismissPrompt()
    }

    fun isIgnoringBatteryOptimizations(): Boolean {
        return SentinelSettingsManager.isIgnoringBatteryOptimizations(appContext)
    }

    fun requestIgnoreBatteryOptimizations() {
        SentinelSettingsManager.launchBatteryOptimizationExemption(appContext)
    }

    fun markBatteryPromptDismissed() {
        settingsController.markBatteryPromptDismissed()
    }

    fun setOnboardingCompleted(completed: Boolean) {
        settingsController.setOnboardingCompleted(completed)
    }

    fun setSpectralThresholdKhz(thresholdKhz: Float) {
        settingsController.setSpectralThresholdKhz(thresholdKhz)
    }

    fun setAutoGroupAlbums(enabled: Boolean) {
        settingsController.setAutoGroupAlbums(enabled)
    }

    fun setIncludeLossyM4a(enabled: Boolean) {
        settingsController.setIncludeLossyM4a(enabled)
    }

    class Factory(private val container: SentinelContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SettingsViewModel(container) as T
        }
    }
}
