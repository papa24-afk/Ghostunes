package com.ghosttunes.mobile

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.ghosttunes.mobile.data.prefs.SettingsRepository
import com.ghosttunes.mobile.handoff.FlickMonitor
import com.ghosttunes.mobile.handoff.FlickSensor
import com.ghosttunes.mobile.handoff.HandoffCoordinator
import com.ghosttunes.mobile.handoff.WaveSensor
import com.ghosttunes.mobile.playback.PlaybackConnection
import com.ghosttunes.mobile.ui.AppRoot
import com.ghosttunes.mobile.ui.theme.GhosttunesTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var playback: PlaybackConnection
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var handoff: HandoffCoordinator
    @Inject lateinit var flickMonitor: FlickMonitor
    @Inject lateinit var locator: com.ghosttunes.mobile.data.net.PcLocator
    @Inject lateinit var beacon: com.ghosttunes.mobile.handoff.ProximityBeacon
    @Inject lateinit var airP2P: com.ghosttunes.mobile.handoff.AirP2P

    private val askBluetooth = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it } && settings.current.bringClose) beacon.hold("app", true)
    }

    /** Set when the notification or a handoff asks to show Now Playing. */
    val openPlayerRequests = MutableStateFlow(0)
    private var flickSensor: FlickSensor? = null
    private var waveSensor: WaveSensor? = null
    private var askedBluetooth = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        playback.connect()
        handleIntent(intent)
        setContent {
            GhosttunesTheme {
                AppRoot(openPlayerRequests = openPlayerRequests)
            }
        }

        // Foreground flick: active while the app is visible, unless the service is already listening
        // (background flick on + music playing), so there's only ever one sensor listener.
        flickSensor = FlickSensor(this, flickMonitor) { handoff.trigger("flick") }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                combine(settings.settings, playback.state, handoff.remote) { s, p, r ->
                    (s.flickEnabled && !(s.flickInBackground && (p.isPlaying || r != null))) to s.flickSensitivity
                }.collect { (on, sensitivity) ->
                    if (on) flickSensor?.start(sensitivity) else flickSensor?.stop()
                }
            }
        }

        // Wave over phone: while the app is on screen. Playing: send it off; not playing: catch it.
        waveSensor = WaveSensor(this) { handoff.onWave() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                settings.settings.collect { s -> if (s.waveEnabled) waveSensor?.start() else waveSensor?.stop() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Quietly re-find the PC if its address changed (new Wi-Fi, hotspot...).
        lifecycleScope.launch { runCatching { locator.ensure(allowScan = false) } }
        handoff.watchDevices(true)
        // Air transfer straight over the Wi-Fi: hear grabs from other phones while on screen.
        airP2P.acquire()
        // "Bring close to PC" while the app is on screen (the service covers playback in the background).
        if (settings.current.bringClose) {
            if (beacon.hasPermission()) beacon.hold("app", true)
            else if (android.os.Build.VERSION.SDK_INT >= 31 && !askedBluetooth) {
                askedBluetooth = true
                askBluetooth.launch(arrayOf(android.Manifest.permission.BLUETOOTH_ADVERTISE, android.Manifest.permission.BLUETOOTH_CONNECT))
            }
        }
    }

    override fun onPause() {
        super.onPause()
        beacon.hold("app", false)
        handoff.watchDevices(false)
        airP2P.release()
        flickSensor?.stop()
        waveSensor?.stop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_PLAYER, false) == true) openPlayerRequests.value++
    }

    companion object {
        const val EXTRA_OPEN_PLAYER = "open_player"
    }
}
