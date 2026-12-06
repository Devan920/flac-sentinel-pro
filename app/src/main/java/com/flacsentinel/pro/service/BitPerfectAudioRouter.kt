package com.flacsentinel.pro.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.flacsentinel.pro.core.jni.NativeAudioBridge
import com.flacsentinel.pro.core.model.UsbDacInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Manages USB Host permissions (`UsbManager`), UAC1/UAC2 descriptor inspection (`USB_CLASS_AUDIO`),
 * Android 14+ Bit-Perfect USB Audio HAL (`AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT`),
 * and C++ Google Oboe Exclusive stream targeting (`PerformanceMode::LowLatency` +
 * `SharingMode::Exclusive` + `AudioDeviceInfo.id`).
 */
class BitPerfectAudioRouter(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val mediaAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .setSpatializationBehavior(AudioAttributes.SPATIALIZATION_BEHAVIOR_NEVER)
        .setIsContentSpatialized(false)
        .build()

    private val _attachedDac = MutableStateFlow<UsbDacInfo?>(null)
    val attachedDac: StateFlow<UsbDacInfo?> = _attachedDac.asStateFlow()

    private val _activeMixerSummary = MutableStateFlow("")
    val activeMixerSummary: StateFlow<String> = _activeMixerSummary.asStateFlow()

    private val lock = Any()
    private var registered = false
    private var usbSystemReceiverRegistered = false
    private var usbPermissionReceiverRegistered = false
    private var preferredRateHz = 44100
    private var preferredBits = 16
    private var lastSafeAttenuatedDeviceId: Int? = null

    private var activeUsbConnection: UsbDeviceConnection? = null
    private var activeUsbDeviceKey: String? = null
    private var activeUsbFd: Int = -1
    private var activeUsbCapabilities: UsbAudioDescriptorCapabilities? = null
    private var activeUsbInterfaceClaimed: Boolean = false
    private val promptedPermissionKeys = mutableSetOf<String>()
    private val deniedPermissionKeys = mutableSetOf<String>()

    @Volatile
    private var usbBitPerfectHalEnabled: Boolean = true

    @Volatile
    private var sampleRatePassthroughEnabled: Boolean = true

    @Volatile
    private var maxOutputSampleRateHz: Int = 0

    @Volatile
    private var floatPrecisionEnabled: Boolean = true

    @Volatile
    private var defaultStartupVolumePercent: Int = 25

    private val usbBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val device = extractUsbDevice(intent)
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    if (device != null && isUsbAudioDevice(device)) {
                        val key = deviceKey(device)
                        synchronized(lock) {
                            deniedPermissionKeys.remove(key)
                            promptedPermissionKeys.remove(key)
                        }
                        if (usbBitPerfectHalEnabled && usbManager?.hasPermission(device) == false) {
                            requestPermissionForDevice(device, forceReprompt = false)
                        }
                        scanConnectedOutputDevices()
                    }
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (device != null) {
                        val key = deviceKey(device)
                        synchronized(lock) {
                            deniedPermissionKeys.remove(key)
                            promptedPermissionKeys.remove(key)
                            if (activeUsbDeviceKey == key) {
                                closeActiveUsbConnectionLocked()
                            }
                        }
                    }
                    scanConnectedOutputDevices()
                }
            }
        }
    }

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_USB_DAC_PERMISSION) return
            val device = extractUsbDevice(intent)
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val targetDevice = device ?: findUsbAudioDevice()
            if (targetDevice != null) {
                val key = deviceKey(targetDevice)
                synchronized(lock) {
                    if (granted) {
                        deniedPermissionKeys.remove(key)
                    } else {
                        deniedPermissionKeys.add(key)
                        closeActiveUsbConnectionLocked()
                    }
                }
                if (granted) {
                    openAndProbeUsbAudioDevice(targetDevice)
                }
            }
            configureBitPerfectOutput(preferredRateHz, preferredBits)
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            val usbAdded = addedDevices.any(::isUsbAudioOutput)
            if (usbAdded) {
                scanConnectedOutputDevices()
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            val stillHasUsb = findUsbOutputAudioDevice() != null || findUsbAudioDevice() != null
            if (!stillHasUsb) {
                synchronized(lock) {
                    lastSafeAttenuatedDeviceId = null
                    closeActiveUsbConnectionLocked()
                }
                _attachedDac.value = null
                _activeMixerSummary.value = ""
                if (NativeAudioBridge.isNativeLoaded) {
                    runCatching {
                        NativeAudioBridge.nativeConfigureBitPerfectOutput(
                            usbConnected = false,
                            halBitPerfectActive = false,
                            usbPermissionGranted = false,
                            usbFd = -1,
                            outputDeviceId = 0,
                            sampleRate = preferredRateHz,
                            bitDepth = preferredBits,
                            androidEncoding = AudioFormat.ENCODING_INVALID,
                            dacName = INTERNAL_SPEAKER_LABEL
                        )
                    }
                }
            } else {
                scanConnectedOutputDevices()
            }
        }
    }

    fun startMonitoring() {
        synchronized(lock) {
            if (registered) return
            registered = true
        }
        runCatching {
            audioManager?.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
        }
        runCatching {
            val sysFilter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(
                appContext,
                usbBroadcastReceiver,
                sysFilter,
                ContextCompat.RECEIVER_EXPORTED
            )
            usbSystemReceiverRegistered = true
        }
        runCatching {
            val permFilter = IntentFilter(ACTION_USB_DAC_PERMISSION)
            ContextCompat.registerReceiver(
                appContext,
                usbPermissionReceiver,
                permFilter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            usbPermissionReceiverRegistered = true
        }
        scanConnectedOutputDevices()
    }

    fun stopMonitoring() {
        val unregSys: Boolean
        val unregPerm: Boolean
        synchronized(lock) {
            if (!registered) return
            registered = false
            unregSys = usbSystemReceiverRegistered
            unregPerm = usbPermissionReceiverRegistered
            usbSystemReceiverRegistered = false
            usbPermissionReceiverRegistered = false
            lastSafeAttenuatedDeviceId = null
            closeActiveUsbConnectionLocked()
        }
        runCatching { audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback) }
        if (unregSys) runCatching { appContext.unregisterReceiver(usbBroadcastReceiver) }
        if (unregPerm) runCatching { appContext.unregisterReceiver(usbPermissionReceiver) }
        _attachedDac.value = null
    }

    fun setUsbBitPerfectModeEnabled(enabled: Boolean) {
        val changed = usbBitPerfectHalEnabled != enabled
        usbBitPerfectHalEnabled = enabled
        if (enabled && changed) {
            requestUsbDacPermission(forceReprompt = false)
        }
        configureBitPerfectOutput(preferredRateHz, preferredBits)
    }

    fun setSampleRatePassthroughEnabled(enabled: Boolean) {
        if (sampleRatePassthroughEnabled == enabled) return
        sampleRatePassthroughEnabled = enabled
        configureBitPerfectOutput(preferredRateHz, preferredBits)
    }

    fun setMaxOutputSampleRateHz(sampleRateHz: Int) {
        if (maxOutputSampleRateHz == sampleRateHz) return
        maxOutputSampleRateHz = sampleRateHz
        configureBitPerfectOutput(preferredRateHz, preferredBits)
    }

    fun setFloatPrecisionEnabled(enabled: Boolean) {
        if (floatPrecisionEnabled == enabled) return
        floatPrecisionEnabled = enabled
        configureBitPerfectOutput(preferredRateHz, preferredBits)
    }

    fun setDefaultStartupVolumePercent(percent: Int) {
        val clamped = percent.coerceIn(5, 100)
        defaultStartupVolumePercent = clamped
        if (NativeAudioBridge.isNativeLoaded) {
            runCatching { NativeAudioBridge.nativeSetDefaultStartupVolumePercent(clamped) }
        }
    }

    fun requestUsbDacPermission(forceReprompt: Boolean = true) {
        val usbDevice = findUsbAudioDevice()
        if (usbDevice == null) {
            scanConnectedOutputDevices()
            return
        }
        val key = deviceKey(usbDevice)
        if (forceReprompt) {
            synchronized(lock) {
                deniedPermissionKeys.remove(key)
                promptedPermissionKeys.remove(key)
            }
        }
        if (usbManager?.hasPermission(usbDevice) == true) {
            openAndProbeUsbAudioDevice(usbDevice)
            configureBitPerfectOutput(preferredRateHz, preferredBits)
        } else {
            requestPermissionForDevice(usbDevice, forceReprompt = forceReprompt)
        }
    }

    fun scanConnectedOutputDevices() {
        val usbOut = findUsbOutputAudioDevice()
        val usbHostDevice = findUsbAudioDevice()
        if (usbOut == null && usbHostDevice == null) {
            synchronized(lock) {
                closeActiveUsbConnectionLocked()
            }
            _attachedDac.value = null
            _activeMixerSummary.value = ""
            if (NativeAudioBridge.isNativeLoaded) {
                runCatching {
                    NativeAudioBridge.nativeConfigureBitPerfectOutput(
                        usbConnected = false,
                        halBitPerfectActive = false,
                        usbPermissionGranted = false,
                        usbFd = -1,
                        outputDeviceId = 0,
                        sampleRate = preferredRateHz,
                        bitDepth = preferredBits,
                        androidEncoding = AudioFormat.ENCODING_INVALID,
                        dacName = INTERNAL_SPEAKER_LABEL
                    )
                }
            }
            return
        }

        val shouldApplyStartupCap = usbOut != null && synchronized(lock) {
            if (lastSafeAttenuatedDeviceId != usbOut.id) {
                lastSafeAttenuatedDeviceId = usbOut.id
                true
            } else {
                false
            }
        }
        if (shouldApplyStartupCap) {
            applySafeMusicStreamStartupCap()
        }

        if (usbHostDevice != null) {
            val mgr = usbManager
            if (mgr != null && mgr.hasPermission(usbHostDevice)) {
                openAndProbeUsbAudioDevice(usbHostDevice)
            } else if (usbBitPerfectHalEnabled && mgr != null) {
                requestPermissionForDevice(usbHostDevice, forceReprompt = false)
            }
        }

        configureBitPerfectOutput(preferredRateHz, preferredBits)
    }

    /**
     * Queries UAC1/UAC2 descriptors (`UsbDeviceConnection`), Android 14+ Bit-Perfect Mixer attributes
     * (`MIXER_BEHAVIOR_BIT_PERFECT`), and pushes the exact device ID, USB FD, and format config
     * down to Google Oboe (`PerformanceMode::LowLatency`, `SharingMode::Exclusive`).
     */
    fun configureBitPerfectOutput(targetSampleRate: Int, targetBitDepth: Int): Boolean {
        var rate = targetSampleRate.coerceAtLeast(44100)
        rate = if (!sampleRatePassthroughEnabled) {
            48000
        } else if (maxOutputSampleRateHz > 0) {
            rate.coerceAtMost(maxOutputSampleRateHz)
        } else {
            rate
        }
        val bits = targetBitDepth.coerceAtLeast(16)
        preferredRateHz = targetSampleRate.coerceAtLeast(44100)
        preferredBits = bits

        val am = audioManager
        val usbOut = findUsbOutputAudioDevice()
        val usbHostDevice = findUsbAudioDevice()
        if (usbOut == null && usbHostDevice == null) {
            synchronized(lock) {
                closeActiveUsbConnectionLocked()
            }
            _attachedDac.value = null
            _activeMixerSummary.value = ""
            if (NativeAudioBridge.isNativeLoaded) {
                runCatching {
                    NativeAudioBridge.nativeConfigureBitPerfectOutput(
                        usbConnected = false,
                        halBitPerfectActive = false,
                        usbPermissionGranted = false,
                        usbFd = -1,
                        outputDeviceId = 0,
                        sampleRate = rate,
                        bitDepth = if (floatPrecisionEnabled) maxOf(bits, 24) else bits,
                        androidEncoding = AudioFormat.ENCODING_INVALID,
                        dacName = INTERNAL_SPEAKER_LABEL
                    )
                }
            }
            return false
        }

        val usbHostKey = usbHostDevice?.let(::deviceKey)
        val hasUsbPermission = usbHostDevice != null && (usbManager?.hasPermission(usbHostDevice) == true)
        val permissionDenied = usbHostKey != null && synchronized(lock) { usbHostKey in deniedPermissionKeys }

        if (hasUsbPermission) {
            usbHostDevice?.let(::openAndProbeUsbAudioDevice)
        }

        val probedCaps: UsbAudioDescriptorCapabilities?
        val openedUsbFd: Int
        val claimedFlag: Boolean
        synchronized(lock) {
            probedCaps = activeUsbCapabilities
            openedUsbFd = if (hasUsbPermission) activeUsbFd else -1
            claimedFlag = if (hasUsbPermission) activeUsbInterfaceClaimed else false
        }

        val audioRates = usbOut?.sampleRates?.toList()?.filter { it > 0 }.orEmpty()
        val descriptorRates = probedCaps?.supportedSampleRates.orEmpty()
        val supportedRates = (descriptorRates + audioRates).distinct().sorted()

        val audioDepths = usbOut?.encodings?.toList()
            ?.mapNotNull { enc -> bitDepthFromEncoding(enc).takeIf { it > 0 } }
            .orEmpty()
        val descriptorDepths = probedCaps?.supportedBitDepths.orEmpty()
        val supportedDepths = (descriptorDepths + audioDepths).distinct().sorted()

        val dacName = buildDeviceName(usbOut, usbHostDevice)
        val exclusiveAllowed = usbBitPerfectHalEnabled && hasUsbPermission

        var halSuccess = false
        var selectedRate = rate
        var selectedDepth = bits
        var selectedEncoding = AudioFormat.ENCODING_INVALID

        if (am != null && usbOut != null) {
            if (!exclusiveAllowed) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    runCatching { am.clearPreferredMixerAttributes(mediaAudioAttributes, usbOut) }
                }
                _activeMixerSummary.value = when {
                    !usbBitPerfectHalEnabled -> "OS MIXER (EXCLUSIVE MODE OFF)"
                    permissionDenied -> "USB PERMISSION DENIED • OS MIXER"
                    else -> "USB PERMISSION REQUIRED • OS MIXER"
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val mixerAttributes = runCatching {
                    am.getSupportedMixerAttributes(usbOut)
                }.getOrNull().orEmpty()

                val mappedCandidates = mixerAttributes.mapIndexed { idx, attr ->
                    MixerCandidate(
                        index = idx,
                        sampleRate = attr.format.sampleRate,
                        encoding = attr.format.encoding,
                        channelMask = attr.format.channelMask,
                        isBitPerfect = attr.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
                    )
                }

                val bestCandidate = selectBestBitPerfectCandidate(
                    candidates = mappedCandidates,
                    targetSampleRate = rate,
                    targetBitDepth = if (floatPrecisionEnabled) maxOf(bits, 32) else bits
                )
                val bestAttr = bestCandidate?.let { mixerAttributes.getOrNull(it.index) }
                if (bestAttr != null) {
                    val applied = runCatching {
                        am.setPreferredMixerAttributes(mediaAudioAttributes, usbOut, bestAttr)
                    }.getOrDefault(false)
                    val verifiedAttr = if (applied) {
                        runCatching { am.getPreferredMixerAttributes(mediaAudioAttributes, usbOut) }.getOrNull()
                    } else {
                        null
                    }
                    val activeAttr = verifiedAttr ?: bestAttr.takeIf { applied }
                    halSuccess = activeAttr?.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
                    if (activeAttr != null && halSuccess) {
                        selectedRate = activeAttr.format.sampleRate
                        selectedEncoding = activeAttr.format.encoding
                        selectedDepth = bitDepthFromEncoding(activeAttr.format.encoding).takeIf { it > 0 } ?: bits
                        _activeMixerSummary.value =
                            "USB DAC EXCLUSIVE (${selectedRate / 1000}kHz ${encodingLabel(selectedEncoding)})"
                    } else {
                        _activeMixerSummary.value = "OBOE EXCLUSIVE • ${rate / 1000}kHz"
                    }
                } else {
                    _activeMixerSummary.value = "OBOE EXCLUSIVE (${if (probedCaps?.isUac2 == true) "UAC2" else "UAC1"})"
                }
            } else {
                _activeMixerSummary.value = "OBOE EXCLUSIVE (${if (probedCaps?.isUac2 == true) "UAC2" else "UAC1"})"
            }
        }

        val finalRates = supportedRates.ifEmpty {
            listOf(44100, 48000, 88200, 96000, 176400, 192000, 384000)
        }
        val finalDepths = supportedDepths.ifEmpty { listOf(16, 24, 32) }

        _attachedDac.value = UsbDacInfo(
            deviceId = usbOut?.id ?: usbHostDevice?.deviceId ?: -1,
            vendorId = usbHostDevice?.vendorId ?: 0,
            productId = usbHostDevice?.productId ?: 0,
            productName = dacName,
            supportedSampleRates = finalRates,
            supportedBitDepths = finalDepths,
            hasPermission = hasUsbPermission,
            permissionDenied = permissionDenied,
            isAttached = true,
            isExclusiveClaimed = exclusiveAllowed,
            interfaceClaimed = claimedFlag,
            isUac2 = probedCaps?.isUac2 == true,
            usbFileDescriptor = openedUsbFd
        )

        if (NativeAudioBridge.isNativeLoaded) {
            runCatching {
                NativeAudioBridge.nativeConfigureBitPerfectOutput(
                    usbConnected = true,
                    halBitPerfectActive = halSuccess && exclusiveAllowed,
                    usbPermissionGranted = exclusiveAllowed,
                    usbFd = if (exclusiveAllowed) openedUsbFd else -1,
                    outputDeviceId = usbOut?.id ?: 0,
                    sampleRate = selectedRate,
                    bitDepth = selectedDepth,
                    androidEncoding = toNativeOboeFormatHint(selectedEncoding),
                    dacName = dacName
                )
            }
        }
        return halSuccess && exclusiveAllowed
    }

    private fun openAndProbeUsbAudioDevice(device: UsbDevice) {
        val mgr = usbManager ?: return
        if (!mgr.hasPermission(device)) return
        val key = deviceKey(device)

        synchronized(lock) {
            if (activeUsbDeviceKey == key && activeUsbConnection != null && activeUsbFd >= 0) {
                return
            }
            closeActiveUsbConnectionLocked()

            val conn = runCatching { mgr.openDevice(device) }.getOrNull() ?: return
            val streamingIntf = findBestAudioStreamingInterface(device)
            // Probe non-destructively with force = false so kernel snd_usb_audio stays attached for Oboe Exclusive ALSA routing
            var probed = false
            if (streamingIntf != null) {
                probed = runCatching { conn.claimInterface(streamingIntf, false) }.getOrDefault(false)
                if (probed) {
                    runCatching { conn.releaseInterface(streamingIntf) }
                }
            }
            val caps = UsbAudioDescriptorParser.parseRawAudioDescriptors(conn.rawDescriptors)
            activeUsbConnection = conn
            activeUsbDeviceKey = key
            activeUsbFd = conn.fileDescriptor
            activeUsbCapabilities = caps
            activeUsbInterfaceClaimed = probed || caps.hasAudioStreamingInterface || streamingIntf != null
        }
    }

    private fun closeActiveUsbConnectionLocked() {
        runCatching { activeUsbConnection?.close() }
        activeUsbConnection = null
        activeUsbDeviceKey = null
        activeUsbFd = -1
        activeUsbCapabilities = null
        activeUsbInterfaceClaimed = false
    }

    private fun requestPermissionForDevice(device: UsbDevice, forceReprompt: Boolean) {
        val mgr = usbManager ?: return
        if (mgr.hasPermission(device)) return
        val key = deviceKey(device)
        synchronized(lock) {
            if (!forceReprompt && (key in promptedPermissionKeys || key in deniedPermissionKeys)) {
                return
            }
            promptedPermissionKeys.add(key)
        }
        val intent = Intent(ACTION_USB_DAC_PERMISSION).apply {
            setPackage(appContext.packageName)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getBroadcast(
            appContext,
            device.deviceId,
            intent,
            flags
        )
        runCatching { mgr.requestPermission(device, pendingIntent) }
    }

    fun adjustMusicStreamVolumeStep(deltaDb: Float): Boolean {
        return adjustMusicStreamVolumeForHud(deltaDb) != null
    }

    /**
     * Adjusts Android media volume silently (`flags = 0`) so our in-app translucent HUD
     * replaces the intrusive system volume dialog while keeping hardware volume buttons exact.
     */
    fun adjustMusicStreamVolumeForHud(deltaDb: Float): Pair<Int, Float>? {
        val am = audioManager ?: return null
        if (am.isVolumeFixed) return null
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val direction = if (deltaDb >= 0f) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        return runCatching {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
            val current = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
            val pct = ((current.toFloat() / maxVol.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
            val db = -60f + (current.toFloat() / maxVol.toFloat()) * 60f
            pct to db
        }.getOrNull()
    }

    fun setMusicStreamVolumeRatio(volumeDb: Float) {
        val am = audioManager ?: return
        if (am.isVolumeFixed) return
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (maxVol <= 0) return
        val clampedDb = volumeDb.coerceIn(-60f, 0f)
        val targetIndex = (((clampedDb + 60f) / 60f) * maxVol).roundToInt().coerceIn(0, maxVol)
        runCatching {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, targetIndex, AudioManager.FLAG_SHOW_UI)
        }
    }

    private fun applySafeMusicStreamStartupCap() {
        val am = audioManager ?: return
        if (am.isVolumeFixed) return
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (maxVol <= 0) return
        val safeIndex = ((defaultStartupVolumePercent.coerceIn(5, 100) / 100f) * maxVol)
            .roundToInt()
            .coerceIn(1, maxVol)
        val current = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (current > safeIndex) {
            runCatching {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, safeIndex, 0)
            }
        }
    }

    private fun findUsbOutputAudioDevice(): AudioDeviceInfo? {
        val am = audioManager ?: return null
        val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        } ?: outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        }
    }

    private fun findUsbAudioDevice(): UsbDevice? {
        val devices = usbManager?.deviceList?.values ?: return null
        return devices.firstOrNull(::isUsbAudioDevice)
    }

    private fun isUsbAudioDevice(device: UsbDevice): Boolean {
        if (device.deviceClass == UsbConstants.USB_CLASS_AUDIO) return true
        for (i in 0 until device.interfaceCount) {
            if (device.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_AUDIO) {
                return true
            }
        }
        return false
    }

    private fun findBestAudioStreamingInterface(device: UsbDevice): UsbInterface? {
        var controlFallback: UsbInterface? = null
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (intf.interfaceClass == UsbConstants.USB_CLASS_AUDIO) {
                if (intf.interfaceSubclass == AUDIO_SUBCLASS_STREAMING && intf.endpointCount > 0) {
                    return intf
                }
                if (controlFallback == null) {
                    controlFallback = intf
                }
            }
        }
        return controlFallback
    }

    private fun deviceKey(device: UsbDevice): String {
        return "${device.vendorId}:${device.productId}:${device.deviceName}"
    }

    @Suppress("DEPRECATION")
    private fun extractUsbDevice(intent: Intent): UsbDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }

    private fun isUsbAudioOutput(info: AudioDeviceInfo): Boolean {
        if (!info.isSink) return false
        return info.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            info.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            info.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
    }

    private fun buildDeviceName(audioDev: AudioDeviceInfo?, usbDevice: UsbDevice?): String {
        val usbProd = usbDevice?.productName?.trim().orEmpty()
        val usbMfr = usbDevice?.manufacturerName?.trim().orEmpty()
        val audioProd = audioDev?.productName?.toString()?.trim().orEmpty()
        return when {
            usbProd.isNotBlank() && !usbProd.equals(Build.MODEL, ignoreCase = true) ->
                if (usbMfr.isNotBlank() && !usbProd.contains(usbMfr, ignoreCase = true)) "$usbMfr $usbProd" else usbProd
            audioProd.isNotBlank() && !audioProd.equals(Build.MODEL, ignoreCase = true) -> audioProd
            else -> "USB Audio DAC"
        }
    }

    data class MixerCandidate(
        val index: Int,
        val sampleRate: Int,
        val encoding: Int,
        val channelMask: Int,
        val isBitPerfect: Boolean
    )

    companion object {
        const val ACTION_USB_DAC_PERMISSION = "com.flacsentinel.pro.action.USB_DAC_PERMISSION"
        private const val AUDIO_SUBCLASS_STREAMING = 2
        private const val INTERNAL_SPEAKER_LABEL = "Oboe Exclusive"

        internal fun toNativeOboeFormatHint(encoding: Int): Int = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> 1
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 2
            AudioFormat.ENCODING_PCM_32BIT -> 3
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }

        internal fun bitDepthFromEncoding(encoding: Int): Int = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> 16
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
            AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 32
            else -> 0
        }

        internal fun selectBestBitPerfectCandidate(
            candidates: List<MixerCandidate>,
            targetSampleRate: Int,
            targetBitDepth: Int
        ): MixerCandidate? {
            val bitPerfect = candidates.filter { it.isBitPerfect }
            if (bitPerfect.isEmpty()) return null

            val stereoMatches = bitPerfect.filter {
                it.channelMask == AudioFormat.CHANNEL_OUT_STEREO || it.channelMask == 0
            }
            val pool = stereoMatches.ifEmpty { bitPerfect }

            return pool.sortedWith(
                compareByDescending<MixerCandidate> { it.sampleRate == targetSampleRate }
                    .thenByDescending { bitDepthScore(it.encoding, targetBitDepth) }
                    .thenByDescending { it.sampleRate }
            ).firstOrNull()
        }

        internal fun encodingLabel(encoding: Int): String = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> "16-BIT"
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-BIT"
            AudioFormat.ENCODING_PCM_32BIT -> "32-BIT"
            AudioFormat.ENCODING_PCM_FLOAT -> "FLOAT32"
            else -> "PCM"
        }

        private fun bitDepthScore(encoding: Int, targetBitDepth: Int): Int {
            val encDepth = bitDepthFromEncoding(encoding)
            return if (targetBitDepth >= 24) {
                when (encoding) {
                    AudioFormat.ENCODING_PCM_32BIT -> 500
                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 480
                    AudioFormat.ENCODING_PCM_FLOAT -> 220
                    AudioFormat.ENCODING_PCM_16BIT -> 100
                    else -> encDepth
                }
            } else {
                when (encoding) {
                    AudioFormat.ENCODING_PCM_16BIT -> 500
                    AudioFormat.ENCODING_PCM_32BIT -> 420
                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 400
                    AudioFormat.ENCODING_PCM_FLOAT -> 200
                    else -> encDepth
                }
            }
        }
    }
}
