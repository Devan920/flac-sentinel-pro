package com.flacsentinel.pro

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.flacsentinel.pro.core.di.SentinelContainer
import com.flacsentinel.pro.ui.navigation.SentinelRoot

class MainActivity : ComponentActivity() {

    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Bind hardware volume keys directly to AudioManager.STREAM_MUSIC
        volumeControlStream = AudioManager.STREAM_MUSIC

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        // Hint Android display scheduler to lock 120 Hz mode when supported by the panel
        runCatching {
            val activeDisplay = display
            val curMode = activeDisplay?.mode
            val highRefreshMode = activeDisplay?.supportedModes
                ?.filter { curMode == null || (it.physicalWidth == curMode.physicalWidth && it.physicalHeight == curMode.physicalHeight) }
                ?.maxByOrNull { it.refreshRate }
            if (highRefreshMode != null && highRefreshMode.refreshRate > 60f) {
                window.attributes = window.attributes.also { lp ->
                    lp.preferredDisplayModeId = highRefreshMode.modeId
                    lp.preferredRefreshRate = highRefreshMode.refreshRate
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                runCatching {
                    requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }

        val container = applicationContext as SentinelContainer
        // Touch playbackCoordinator early so AudioDeviceCallback monitors DAC attach/detach
        container.playbackCoordinator

        setContent {
            SentinelRoot(container = container)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val coordinator = (applicationContext as? SentinelContainer)?.playbackCoordinator
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val deltaDb = if (code == KeyEvent.KEYCODE_VOLUME_UP) 2.0f else -2.0f
                if (coordinator != null && coordinator.adjustUsbVolumeStep(deltaDb)) {
                    return true
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                return true
            }
        }
        if (code == KeyEvent.KEYCODE_HEADSETHOOK ||
            code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
            code == KeyEvent.KEYCODE_MEDIA_NEXT ||
            code == KeyEvent.KEYCODE_MEDIA_PREVIOUS ||
            code == KeyEvent.KEYCODE_MEDIA_PLAY ||
            code == KeyEvent.KEYCODE_MEDIA_PAUSE ||
            code == KeyEvent.KEYCODE_MEDIA_STOP
        ) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (coordinator?.handleMediaButtonKeyEvent(code, event.repeatCount) == true) {
                    return true
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }
}
