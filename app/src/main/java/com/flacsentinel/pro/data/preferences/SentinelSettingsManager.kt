package com.flacsentinel.pro.data.preferences

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import com.flacsentinel.pro.BuildConfig
import com.flacsentinel.pro.core.jni.NativeAudioBridge
import com.flacsentinel.pro.core.model.UserSettingsState
import com.flacsentinel.pro.domain.SettingsController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Persistent audio, USB DAC safety, playback, and OTA update settings backed by SharedPreferences.
 */
class SentinelSettingsManager(
    context: Context,
    private val onUsbExclusiveChanged: (Boolean) -> Unit = {},
    private val onStartupVolumeChanged: (Int) -> Unit = {},
    private val onSampleRatePassthroughChanged: (Boolean) -> Unit = {},
    private val onMaxOutputSampleRateChanged: (Int) -> Unit = {},
    private val onFloatPrecisionChanged: (Boolean) -> Unit = {},
    private val onGaplessChanged: (Boolean) -> Unit = {},
    private val onReplayGainChanged: (Boolean) -> Unit = {},
    private val onAutoVerifySpectralChanged: (Boolean) -> Unit = {},
    private val onAutoGroupAlbumsChanged: (Boolean) -> Unit = {},
    private val onIncludeLossyM4aChanged: (Boolean) -> Unit = {}
) : SettingsController {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(
        UserSettingsState(
            usbExclusiveModeEnabled = prefs.getBoolean(KEY_USB_EXCLUSIVE, true),
            sampleRatePassthroughEnabled = prefs.getBoolean(KEY_SAMPLE_RATE_PASSTHROUGH, true),
            maxOutputSampleRateHz = sanitizeMaxSampleRate(prefs.getInt(KEY_MAX_OUTPUT_SAMPLE_RATE, 0)),
            floatPrecisionEnabled = prefs.getBoolean(KEY_FLOAT_PRECISION, true),
            gaplessPlaybackEnabled = prefs.getBoolean(KEY_GAPLESS_PLAYBACK, true),
            replayGainEnabled = prefs.getBoolean(KEY_REPLAY_GAIN, false),
            keepScreenOnEnabled = prefs.getBoolean(KEY_KEEP_SCREEN_ON, false),
            autoVerifySpectralIntegrity = prefs.getBoolean(KEY_AUTO_VERIFY_SPECTRAL, true),
            defaultStartupVolumePercent = prefs.getInt(KEY_STARTUP_VOL_PCT, DEFAULT_STARTUP_VOLUME_PCT)
                .coerceIn(5, 100),
            otaOwner = prefs.getString(KEY_OTA_OWNER, BuildConfig.GITHUB_OWNER)
                ?.trim()
                ?.ifBlank { BuildConfig.GITHUB_OWNER }
                ?: BuildConfig.GITHUB_OWNER,
            otaRepo = prefs.getString(KEY_OTA_REPO, BuildConfig.GITHUB_REPO)
                ?.trim()
                ?.ifBlank { BuildConfig.GITHUB_REPO }
                ?: BuildConfig.GITHUB_REPO,
            batteryOptimizationPromptDismissed = prefs.getBoolean(KEY_BATTERY_PROMPT_DISMISSED, false),
            onboardingCompleted = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false),
            spectralThresholdKhz = prefs.getFloat(KEY_SPECTRAL_THRESHOLD_KHZ, DEFAULT_SPECTRAL_THRESHOLD_KHZ)
                .coerceIn(15.0f, 22.0f),
            autoGroupAlbums = prefs.getBoolean(KEY_AUTO_GROUP_ALBUMS, true),
            includeLossyM4a = prefs.getBoolean(KEY_INCLUDE_LOSSY_M4A, false)
        )
    )
    override val settings: StateFlow<UserSettingsState> = _settings.asStateFlow()

    init {
        val current = _settings.value
        if (NativeAudioBridge.isNativeLoaded) {
            NativeAudioBridge.nativeSetDefaultStartupVolumePercent(current.defaultStartupVolumePercent)
        }
        onStartupVolumeChanged(current.defaultStartupVolumePercent)
        onSampleRatePassthroughChanged(current.sampleRatePassthroughEnabled)
        onMaxOutputSampleRateChanged(current.maxOutputSampleRateHz)
        onFloatPrecisionChanged(current.floatPrecisionEnabled)
        onGaplessChanged(current.gaplessPlaybackEnabled)
        onReplayGainChanged(current.replayGainEnabled)
        onAutoVerifySpectralChanged(current.autoVerifySpectralIntegrity)
        onUsbExclusiveChanged(current.usbExclusiveModeEnabled)
        onAutoGroupAlbumsChanged(current.autoGroupAlbums)
        onIncludeLossyM4aChanged(current.includeLossyM4a)
    }

    override fun setUsbExclusiveModeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_USB_EXCLUSIVE, enabled).apply()
        _settings.update { it.copy(usbExclusiveModeEnabled = enabled) }
        onUsbExclusiveChanged(enabled)
    }

    override fun setSampleRatePassthroughEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SAMPLE_RATE_PASSTHROUGH, enabled).apply()
        _settings.update { it.copy(sampleRatePassthroughEnabled = enabled) }
        onSampleRatePassthroughChanged(enabled)
    }

    override fun setMaxOutputSampleRateHz(sampleRateHz: Int) {
        val clean = sanitizeMaxSampleRate(sampleRateHz)
        prefs.edit().putInt(KEY_MAX_OUTPUT_SAMPLE_RATE, clean).apply()
        _settings.update { it.copy(maxOutputSampleRateHz = clean) }
        onMaxOutputSampleRateChanged(clean)
    }

    override fun setFloatPrecisionEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FLOAT_PRECISION, enabled).apply()
        _settings.update { it.copy(floatPrecisionEnabled = enabled) }
        onFloatPrecisionChanged(enabled)
    }

    override fun setGaplessPlaybackEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GAPLESS_PLAYBACK, enabled).apply()
        _settings.update { it.copy(gaplessPlaybackEnabled = enabled) }
        onGaplessChanged(enabled)
    }

    override fun setReplayGainEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_REPLAY_GAIN, enabled).apply()
        _settings.update { it.copy(replayGainEnabled = enabled) }
        onReplayGainChanged(enabled)
    }

    override fun setKeepScreenOnEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, enabled).apply()
        _settings.update { it.copy(keepScreenOnEnabled = enabled) }
    }

    override fun setAutoVerifySpectralIntegrity(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_VERIFY_SPECTRAL, enabled).apply()
        _settings.update { it.copy(autoVerifySpectralIntegrity = enabled) }
        onAutoVerifySpectralChanged(enabled)
    }

    override fun setDefaultStartupVolumePercent(percent: Int) {
        val clamped = percent.coerceIn(5, 100)
        prefs.edit().putInt(KEY_STARTUP_VOL_PCT, clamped).apply()
        _settings.update { it.copy(defaultStartupVolumePercent = clamped) }
        if (NativeAudioBridge.isNativeLoaded) {
            NativeAudioBridge.nativeSetDefaultStartupVolumePercent(clamped)
        }
        onStartupVolumeChanged(clamped)
    }

    override fun setOtaRepository(owner: String, repo: String) {
        val cleanOwner = owner.trim().ifBlank { BuildConfig.GITHUB_OWNER }
        val cleanRepo = repo.trim().ifBlank { BuildConfig.GITHUB_REPO }
        prefs.edit()
            .putString(KEY_OTA_OWNER, cleanOwner)
            .putString(KEY_OTA_REPO, cleanRepo)
            .apply()
        _settings.update { it.copy(otaOwner = cleanOwner, otaRepo = cleanRepo) }
    }

    override fun markBatteryPromptDismissed() {
        prefs.edit().putBoolean(KEY_BATTERY_PROMPT_DISMISSED, true).apply()
        _settings.update { it.copy(batteryOptimizationPromptDismissed = true) }
    }

    override fun setOnboardingCompleted(completed: Boolean) {
        prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed).apply()
        _settings.update { it.copy(onboardingCompleted = completed) }
    }

    override fun setSpectralThresholdKhz(thresholdKhz: Float) {
        val clamped = thresholdKhz.coerceIn(15.0f, 22.0f)
        prefs.edit().putFloat(KEY_SPECTRAL_THRESHOLD_KHZ, clamped).apply()
        _settings.update { it.copy(spectralThresholdKhz = clamped) }
    }

    override fun setAutoGroupAlbums(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_GROUP_ALBUMS, enabled).apply()
        _settings.update { it.copy(autoGroupAlbums = enabled) }
        onAutoGroupAlbumsChanged(enabled)
    }

    override fun setIncludeLossyM4a(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_INCLUDE_LOSSY_M4A, enabled).apply()
        _settings.update { it.copy(includeLossyM4a = enabled) }
        onIncludeLossyM4aChanged(enabled)
    }

    private fun sanitizeMaxSampleRate(rate: Int): Int = when (rate) {
        96000, 192000, 384000 -> rate
        else -> 0
    }

    companion object {
        private const val PREFS_NAME = "flac_sentinel_settings"
        private const val KEY_USB_EXCLUSIVE = "usb_exclusive_mode_enabled"
        private const val KEY_SAMPLE_RATE_PASSTHROUGH = "sample_rate_passthrough_enabled"
        private const val KEY_MAX_OUTPUT_SAMPLE_RATE = "max_output_sample_rate_hz"
        private const val KEY_FLOAT_PRECISION = "float_precision_enabled"
        private const val KEY_GAPLESS_PLAYBACK = "gapless_playback_enabled"
        private const val KEY_REPLAY_GAIN = "replay_gain_enabled"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on_enabled"
        private const val KEY_AUTO_VERIFY_SPECTRAL = "auto_verify_spectral_integrity"
        private const val KEY_STARTUP_VOL_PCT = "default_startup_volume_percent"
        private const val KEY_OTA_OWNER = "ota_github_owner"
        private const val KEY_OTA_REPO = "ota_github_repo"
        private const val KEY_BATTERY_PROMPT_DISMISSED = "battery_prompt_dismissed"
        private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
        private const val KEY_SPECTRAL_THRESHOLD_KHZ = "spectral_threshold_khz"
        private const val KEY_AUTO_GROUP_ALBUMS = "auto_group_albums"
        private const val KEY_INCLUDE_LOSSY_M4A = "include_lossy_m4a"
        const val DEFAULT_STARTUP_VOLUME_PCT = 25
        const val DEFAULT_SPECTRAL_THRESHOLD_KHZ = 19.5f

        fun isIgnoringBatteryOptimizations(context: Context): Boolean {
            val pm = context.applicationContext.getSystemService(PowerManager::class.java) ?: return false
            return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }
                .getOrDefault(false)
        }

        @SuppressLint("BatteryLife")
        fun launchBatteryOptimizationExemption(context: Context) {
            val appCtx = context.applicationContext
            val direct = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${appCtx.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launchedDirect = runCatching {
                appCtx.startActivity(direct)
                true
            }.getOrDefault(false)

            if (!launchedDirect) {
                runCatching {
                    appCtx.startActivity(
                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                }.onFailure {
                    runCatching {
                        appCtx.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${appCtx.packageName}")
                            ).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                        )
                    }
                }
            }
        }
    }
}
