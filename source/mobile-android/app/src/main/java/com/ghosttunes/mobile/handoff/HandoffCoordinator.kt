package com.ghosttunes.mobile.handoff

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.ghosttunes.mobile.data.model.CommandRequest
import com.ghosttunes.mobile.data.model.DesktopState
import com.ghosttunes.mobile.data.model.HandoffSnapshot
import com.ghosttunes.mobile.data.model.PushRequest
import com.ghosttunes.mobile.data.model.ReleaseRequest
import com.ghosttunes.mobile.data.model.Track
import com.ghosttunes.mobile.data.net.GhosttunesApi
import com.ghosttunes.mobile.playback.PlaybackConnection
import com.ghosttunes.mobile.playback.fadeOutAndPause
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import com.ghosttunes.mobile.data.model.AirGrabRequest
import com.ghosttunes.mobile.data.model.AirDropRequest
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

sealed interface HandoffStatus {
    val message: String
    val terminal: Boolean

    data class Working(override val message: String) : HandoffStatus { override val terminal = false }
    data class Done(override val message: String) : HandoffStatus { override val terminal = true }
    data class Failed(override val message: String) : HandoffStatus { override val terminal = true }
}

/** The phone is controlling the PC (Spotify Connect style). Position is valid at [fetchedAt] (elapsedRealtime). */
data class RemoteState(
    /** Name of the device being controlled (PC model or phone name). */
    val pcName: String,
    val track: Track,
    val isPlaying: Boolean,
    val positionSec: Double,
    val durationSec: Double,
    val fetchedAt: Long,
    val deviceId: String = "pc",
    /** The controlled device's volume (0..1), when known. */
    val volume: Double? = null,
    /** The controlled device's queue (its Up Next), and where it is in it. */
    val queue: List<Track> = emptyList(),
    val queueIndex: Int = -1,
) {
    fun positionNow(): Double {
        val p = if (isPlaying) positionSec + (SystemClock.elapsedRealtime() - fetchedAt) / 1000.0 else positionSec
        return if (durationSec > 0) p.coerceAtMost(durationSec) else p
    }
}

/**
 * Moves playback between this phone and Ghosttunes on the PC (serverHandoff.js protocol).
 * PUSH when the phone is playing, PULL when it isn't. After a push the phone becomes a remote for the PC.
 */
@Singleton
class HandoffCoordinator @Inject constructor(
    private val context: Context,
    private val api: GhosttunesApi,
    private val playback: PlaybackConnection,
    private val scope: CoroutineScope,
    private val locator: com.ghosttunes.mobile.data.net.PcLocator,
    private val direct: com.ghosttunes.mobile.data.direct.DirectSource,
    private val settings: com.ghosttunes.mobile.data.prefs.SettingsRepository,
    private val link: dagger.Lazy<PcLink>,
    private val beacon: ProximityBeacon,
    private val p2p: AirP2P,
    private val videoMode: dagger.Lazy<com.ghosttunes.mobile.playback.VideoMode>,
) {
    private val _devices = MutableStateFlow<List<com.ghosttunes.mobile.data.model.Device>>(emptyList())
    /** Other devices (the PC and other phones), refreshed while the app is on screen. */
    val devices: StateFlow<List<com.ghosttunes.mobile.data.model.Device>> = _devices
    private var watchJob: Job? = null

    /** One-shot events that drive the transfer animation. */
    sealed interface Transfer {
        val track: Track
        data class ToPc(override val track: Track) : Transfer
        data class ToPhone(override val track: Track) : Transfer
        /** Air transfer: the song is lifted off this phone into your hand (follows [airPalm]). */
        data class Lift(override val track: Track) : Transfer
    }
    private val _transfers = MutableSharedFlow<Transfer>(extraBufferCapacity = 4)
    val transfers: SharedFlow<Transfer> = _transfers

    private val _status = MutableStateFlow<HandoffStatus?>(null)
    /** Only failures are shown to the user; success is the animation. */
    val status: StateFlow<HandoffStatus?> = _status

    private val _remote = MutableStateFlow<RemoteState?>(null)
    val remote: StateFlow<RemoteState?> = _remote

    private var lastTriggerAt = 0L
    private var job: Job? = null
    private var clearJob: Job? = null
    private var remoteJob: Job? = null
    private var pcName: String = "your PC"
    private var warmedId: String? = null

    init {
        p2p.myId = { beacon.id }
        p2p.onTaken = { id -> onAirTaken(id) }
        // Songs other devices play: get them ready here, so catching one starts at once.
        val warmed = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
        p2p.onNowPlaying = { id ->
            if (warmed.add(id)) scope.launch(Dispatchers.IO) { runCatching { direct.stream(id, settings.current.lowQualityStreaming) } }
            if (warmed.size > 30) warmed.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
        }
        // And tell them what this phone plays (on change, and every 20 s while playing).
        scope.launch {
            var lastId: String? = null
            var lastAt = 0L
            while (true) {
                val st = playback.state.value
                val id = st.current?.id
                if (st.isPlaying && id != null && (id != lastId || SystemClock.elapsedRealtime() - lastAt > 20_000)) {
                    lastId = id; lastAt = SystemClock.elapsedRealtime()
                    p2p.announceNowPlaying(id)
                }
                delay(2_000)
            }
        }
        watchIncoming()
        // Playing something on the phone ends remote mode.
        scope.launch {
            playback.state.collect { s -> if (s.isPlaying && _remote.value != null && job?.isActive != true) stopRemote() }
        }
    }

    /** This phone's name as set in its settings ("Galaxy S21"), else its model. */
    val deviceName: String get() = link.get().phoneName

    /** Debounced (NFC can fire twice; flick + button within 2 s count once). */
    fun trigger(source: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastTriggerAt < DEBOUNCE_MS || job?.isActive == true) return false
        lastTriggerAt = now
        Log.i(TAG, "trigger from $source")
        quiet = source == "near"
        job = scope.launch { run() }
        return true
    }

    /** Proximity triggers fail silently (walking past the PC shouldn't pop up errors). */
    private var quiet = false

    private fun show(status: HandoffStatus?) {
        if (quiet && status is HandoffStatus.Failed) return
        clearJob?.cancel()
        _status.value = status
        if (status?.terminal == true) {
            clearJob = scope.launch { delay(3_200); if (_status.value === status) _status.value = null }
        }
    }

    private suspend fun run() {
        try {
            // Already connected (Wi-Fi or Bluetooth)? Go straight away. Else a quick look for the PC
            // (max 4 s, so a shake is never stuck for long); a full search carries on in the background
            // and the next shake works as soon as it finds the PC.
            if (link.get().via.value == null) {
                val found = withTimeoutOrNull(4_000) { locator.ensure(allowScan = false) }
                if (found == null) {
                    scope.launch { runCatching { locator.ensure(allowScan = true) } }
                    show(HandoffStatus.Failed(DESKTOP_OFFLINE))
                    return
                }
            }
            val controller = playback.controller()
            val (playing, current) = withContext(Dispatchers.Main) { controller.isPlaying to controller.currentMediaItem }
            if (playing && current != null) push() else pull()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            show(HandoffStatus.Failed(UNREACHABLE))
        } catch (e: Exception) {
            Log.w(TAG, "handoff failed", e)
            show(HandoffStatus.Failed(UNREACHABLE))
        }
    }

    // ------------------------------------------------------------------ PUSH

    private suspend fun push() {
        val controller = playback.controller()
        val state = playback.state.value
        val (index, positionSec) = withContext(Dispatchers.Main) {
            controller.currentMediaItemIndex to controller.currentPosition / 1000.0
        }
        val snapshot = buildSnapshot(state.queue, index, positionSec, deviceName)?.copy(view = currentView()) ?: return

        // Hard limits on every call: a stale connection fails in seconds, never hangs a shake.
        val response = withTimeoutOrNull(CALL_TIMEOUT_MS) { withContext(Dispatchers.IO) { api.push(PushRequest(snapshot)) } }
            ?: run { reconnectSoon(); show(HandoffStatus.Failed(UNREACHABLE)); return }
        if (response.code() == 409) {
            show(HandoffStatus.Failed(DESKTOP_OFFLINE))
            return
        }
        val id = response.body()?.id
        if (!response.isSuccessful || id == null) {
            show(HandoffStatus.Failed(UNREACHABLE))
            return
        }
        // The PC has it: throw the art now (the phone keeps playing until the PC is audible).
        _transfers.tryEmit(Transfer.ToPc(snapshot.track))
        context.vibrate(20)

        val result = withTimeoutOrNull(PUSH_TIMEOUT_MS) {
            while (true) {
                delay(150)
                val s = withTimeoutOrNull(2_500) { runCatching { withContext(Dispatchers.IO) { api.handoffStatus(id) } }.getOrNull() } ?: continue
                if (s.status == "playing" || s.status == "failed") return@withTimeoutOrNull s
            }
            @Suppress("UNREACHABLE_CODE") null
        }
        when (result?.status) {
            "playing" -> {
                withContext(Dispatchers.Main) { fadeOutAndPause(controller, 450) }
                _status.value = HandoffStatus.Done("")
                startRemote(snapshot.track, snapshot.position)
            }
            "failed" -> show(HandoffStatus.Failed("Your PC couldn't play this song."))
            else -> {
                withTimeoutOrNull(CALL_TIMEOUT_MS) { runCatching { withContext(Dispatchers.IO) { api.release(ReleaseRequest("timeout")) } } }
                show(HandoffStatus.Failed("Your PC didn't start in time."))
            }
        }
    }

    // ------------------------------------------------------------------ PULL

    private suspend fun pull() {
        val desktop: DesktopState = withTimeoutOrNull(CALL_TIMEOUT_MS) { withContext(Dispatchers.IO) { api.desktop() } }
            ?: run { reconnectSoon(); show(HandoffStatus.Failed(UNREACHABLE)); return }
        val receivedAt = SystemClock.elapsedRealtime()
        if (desktop.name.isNotBlank()) pcName = desktop.name
        if (!desktop.online) {
            show(HandoffStatus.Failed(DESKTOP_OFFLINE))
            return
        }
        val np = desktop.nowPlaying
        if (np == null || !np.isPlaying) {
            show(HandoffStatus.Failed("Nothing is playing on your PC."))
            return
        }
        stopRemote()
        val queue = np.queue.ifEmpty { listOf(np.track) }
        val index = queue.indexOfFirst { it.id == np.track.id }.takeIf { it >= 0 } ?: 0
        fun target() = np.position + (SystemClock.elapsedRealtime() - receivedAt) / 1000.0
        val controller = playback.controller()
        _transfers.tryEmit(Transfer.ToPhone(np.track))
        com.ghosttunes.mobile.playback.StreamHints.preferPc += np.track.id
        applyView(np.view)
        playback.playAndAwait(queue, index, ((target() + START_LATENCY_SEC) * 1000).toLong())

        // Wait until ExoPlayer is actually playing this track, then land on the exact second.
        val started = withTimeoutOrNull(PULL_TIMEOUT_MS) {
            while (true) {
                val ok = withContext(Dispatchers.Main) { controller.isPlaying && controller.currentMediaItem?.mediaId == np.track.id }
                if (ok) return@withTimeoutOrNull true
                delay(80)
            }
            @Suppress("UNREACHABLE_CODE") false
        } ?: false
        if (!started) {
            show(HandoffStatus.Failed("Couldn't start playback on your phone."))
            return
        }
        withContext(Dispatchers.Main) {
            val wantMs = (target() * 1000).toLong()
            if (abs(controller.currentPosition - wantMs) > 250) controller.seekTo(wantMs)
        }
        withTimeoutOrNull(CALL_TIMEOUT_MS) { runCatching { withContext(Dispatchers.IO) { api.release(ReleaseRequest("pulled")) } } }
        context.vibrate(20)
        _status.value = HandoffStatus.Done("")
    }

    // ------------------------------------------------------------------ remote (phone controls the PC)

    private fun startRemote(track: Track, position: Double, deviceId: String = "pc", name: String = pcName, playing: Boolean = true) {
        _remote.value = RemoteState(name, track, playing, position, lengthOf(track), SystemClock.elapsedRealtime(), deviceId)
        remoteJob?.cancel()
        remoteJob = scope.launch {
            var misses = 0
            while (isActive) {
                val list = runCatching { withContext(Dispatchers.IO) { api.devices().devices } }.getOrNull()
                val at = SystemClock.elapsedRealtime()
                val d = list?.firstOrNull { it.id == deviceId }
                if (list != null) _devices.value = list.filter { it.id != beacon.id }
                if (d == null || !d.online) {
                    if (++misses >= 5) { _remote.value = null; break }
                } else {
                    misses = 0
                    if (d.id == "pc" && d.name.isNotBlank()) pcName = d.name
                    val np = d.nowPlaying
                    // Have the song ready on this phone too, so taking it back is instant.
                    if (np != null && np.track.id != warmedId) {
                        warmedId = np.track.id
                        launch(Dispatchers.IO) { runCatching { direct.stream(np.track.id, settings.current.lowQualityStreaming) } }
                    }
                    if (np != null && _remote.value != null) {
                        // Keep a volume we just changed by tilting until the PC reports it back.
                        val vol = if (SystemClock.elapsedRealtime() - lastVolumeChange < 3_000) _remote.value?.volume ?: d.volume else d.volume
                        _remote.value = RemoteState(d.name.ifBlank { name }, np.track, np.isPlaying, np.position, lengthOf(np.track).takeIf { it > 0 } ?: (_remote.value?.takeIf { r -> r.track.id == np.track.id }?.durationSec ?: 0.0), at, deviceId, vol, np.queue, np.queueIndex)
                    }
                }
                delay(1_000)
            }
        }
    }

    /**
     * You picked a song on the phone while the PC (or another phone) was playing: that device pauses and
     * the music comes back to this phone.
     */
    fun leaveRemote() {
        val target = _remote.value?.deviceId ?: return
        stopRemote()
        scope.launch { runCatching { withContext(Dispatchers.IO) { api.deviceCommand(target, CommandRequest("pause", null)) } } }
    }

    fun stopRemote() {
        remoteJob?.cancel()
        remoteJob = null
        _remote.value = null
    }

    private fun command(action: String, position: Double? = null) {
        scope.launch {
            val target = _remote.value?.deviceId ?: "pc"
            runCatching { withContext(Dispatchers.IO) { api.deviceCommand(target, CommandRequest(action, position)) } }
                .onFailure { show(HandoffStatus.Failed(UNREACHABLE)) }
        }
    }

    fun remoteToggle() {
        val r = _remote.value ?: return
        _remote.value = r.copy(isPlaying = !r.isPlaying, positionSec = r.positionNow(), fetchedAt = SystemClock.elapsedRealtime())
        command(if (r.isPlaying) "pause" else "play")
    }

    private var lastVolumeChange = 0L

    /** Tilt: the controlled device's volume up (+) or down (-) by [delta] (0.1 = 10 %). */
    fun remoteVolume(delta: Double) {
        val r = _remote.value ?: return
        lastVolumeChange = SystemClock.elapsedRealtime()
        r.volume?.let { _remote.value = r.copy(volume = (it + delta).coerceIn(0.0, 1.0)) }
        command("volume", delta)
    }

    fun remoteNext() = command("next")

    /** Play a song from the controlled device's queue (its Up Next), on that device. */
    fun remoteSkipTo(index: Int) {
        val r = _remote.value ?: return
        r.queue.getOrNull(index)?.let { t -> _remote.value = r.copy(track = t, queueIndex = index, positionSec = 0.0, fetchedAt = SystemClock.elapsedRealtime()) }
        command("skipto", index.toDouble())
    }
    fun remotePrevious() = command("previous")

    fun remoteSeek(sec: Double) {
        _remote.value = _remote.value?.copy(positionSec = sec, fetchedAt = SystemClock.elapsedRealtime())
        command("seek", sec)
    }

    /** "This phone" in the device picker: continue the controlled device's song here. */
    fun continueOnPhone() {
        if (job?.isActive == true) return
        lastTriggerAt = SystemClock.elapsedRealtime()
        val target = _remote.value?.deviceId ?: "pc"
        job = scope.launch {
            try {
                if (target == "pc") pull() else takeOverFromPhone(target)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                show(HandoffStatus.Failed(UNREACHABLE))
            }
        }
    }

    // ------------------------------------------------------------------ Connect: any device

    /** Refresh the device list every 3 s while the app is on screen; pick up music playing elsewhere. */
    fun watchDevices(on: Boolean) {
        watchJob?.cancel()
        if (!on) return
        watchJob = scope.launch {
            while (isActive) {
                val list = runCatching { withContext(Dispatchers.IO) { api.devices().devices } }.getOrNull()
                if (list != null) {
                    val others = list.filter { it.id != beacon.id && it.online }
                    _devices.value = others
                    if (_remote.value == null && !playback.state.value.isPlaying && job?.isActive != true) {
                        // Nothing playing here but something elsewhere: show it with working controls.
                        others.firstOrNull { it.nowPlaying?.isPlaying == true }?.let { d ->
                            val np = d.nowPlaying!!
                            startRemote(np.track, np.position, d.id, d.name, playing = true)
                        }
                    }
                }
                delay(3_000)
            }
        }
    }

    /** Device picker: send music there if this phone is playing; otherwise control what it's playing. */
    fun selectDevice(device: com.ghosttunes.mobile.data.model.Device) {
        if (job?.isActive == true) return
        lastTriggerAt = SystemClock.elapsedRealtime()
        quiet = false
        job = scope.launch {
            try {
                val playingHere = playback.state.value.isPlaying
                val np = device.nowPlaying
                when {
                    playingHere && device.id == "pc" -> push()
                    playingHere -> sendToPhone(device)
                    np != null -> startRemote(np.track, np.position, device.id, device.name, np.isPlaying)
                    else -> show(HandoffStatus.Failed("Nothing is playing on ${device.name}."))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                show(HandoffStatus.Failed(UNREACHABLE))
            }
        }
    }

    private suspend fun sendToPhone(device: com.ghosttunes.mobile.data.model.Device) {
        val controller = playback.controller()
        val state = playback.state.value
        val (index, positionSec) = withContext(Dispatchers.Main) { controller.currentMediaItemIndex to controller.currentPosition / 1000.0 }
        val snapshot = buildSnapshot(state.queue, index, positionSec, deviceName)?.copy(view = currentView()) ?: return
        val r = withTimeoutOrNull(CALL_TIMEOUT_MS) { withContext(Dispatchers.IO) { api.devicePlay(device.id, PushRequest(snapshot)) } }
            ?: run { show(HandoffStatus.Failed("${device.name} isn't reachable.")); return }
        if (!r.isSuccessful) { show(HandoffStatus.Failed("${device.name} isn't reachable.")); return }
        _transfers.tryEmit(Transfer.ToPc(snapshot.track))
        context.vibrate(20)
        // Wait until that phone reports it's playing, then fade out here.
        val started = withTimeoutOrNull(12_000) {
            while (true) {
                delay(300)
                val d = runCatching { withContext(Dispatchers.IO) { api.devices().devices } }.getOrNull()?.firstOrNull { it.id == device.id }
                val dnp = d?.nowPlaying
                if (dnp != null && dnp.isPlaying && dnp.track.id == snapshot.track.id) return@withTimeoutOrNull true
            }
            @Suppress("UNREACHABLE_CODE") false
        } ?: false
        if (started) {
            withContext(Dispatchers.Main) { fadeOutAndPause(controller, 450) }
            startRemote(snapshot.track, snapshot.position, device.id, device.name)
        } else {
            show(HandoffStatus.Failed("${device.name} didn't start in time."))
        }
    }

    private suspend fun takeOverFromPhone(id: String) {
        val d = withContext(Dispatchers.IO) { api.devices().devices }.firstOrNull { it.id == id } ?: return
        val np = d.nowPlaying ?: run { show(HandoffStatus.Failed("Nothing is playing on ${d.name}.")); return }
        stopRemote()
        val queue = np.queue.ifEmpty { listOf(np.track) }
        val index = queue.indexOfFirst { it.id == np.track.id }.coerceAtLeast(0)
        _transfers.tryEmit(Transfer.ToPhone(np.track))
        applyView(np.view)
        playback.playAndAwait(queue, index, ((np.position + START_LATENCY_SEC) * 1000).toLong())
        runCatching { withContext(Dispatchers.IO) { api.deviceCommand(id, CommandRequest("pause")) } }
        context.vibrate(20)
    }

    // ------------------------------------------------------------------ song / video / lyrics view

    private val _lyricsOpen = MutableStateFlow(false)
    /** Now Playing tells us whether the lyrics are open. */
    fun setLyricsOpen(open: Boolean) { _lyricsOpen.value = open }
    private val _viewRequests = MutableSharedFlow<String>(extraBufferCapacity = 2)
    /** "lyrics": open Now Playing on the lyrics (music arrived from a device that showed them). */
    val viewRequests: SharedFlow<String> = _viewRequests

    /** What this phone shows: its video, the lyrics, or just the song. Sent along when the music moves. */
    fun currentView(): String = when {
        runCatching { videoMode.get().enabled.value }.getOrDefault(false) -> "video"
        _lyricsOpen.value -> "lyrics"
        else -> "song"
    }

    /**
     * Music arrived: keep what this phone shows (video stays video, lyrics stay lyrics, now for the new
     * song); if it was just the song, show what the sending device showed.
     */
    fun applyView(incoming: String?) {
        val here = currentView()
        val view = if (here != "song") here else incoming ?: "song"
        when (view) {
            "video" -> runCatching { videoMode.get().setEnabled(true) }
            "lyrics" -> _viewRequests.tryEmit("lyrics")
        }
    }

    // ------------------------------------------------------------------ air transfer

    private val _airPalm = MutableStateFlow<AirGesture.Point?>(null)
    /** Where your hand is over the front camera (0..1, mirrored), for the lift animation. */
    val airPalm: StateFlow<AirGesture.Point?> = _airPalm
    fun setAirPalm(p: AirGesture.Point?) { _airPalm.value = p }

    /** Air transfer couldn't start (no camera, model failed): say so instead of silently doing nothing. */
    fun airProblem(message: String) { show(HandoffStatus.Failed(message)) }

    /** The id of the song this phone has in the air right now. */
    @Volatile private var airMine: String? = null

    /**
     * Grab (open hand -> fist, or a wave in the dark): lift what this phone plays into the air. Any other
     * phone or PC can drop it within 10 s; then it plays there and stops here (the PC tells us). If no one
     * catches it, it comes back. [fallbackToPcAfterMs]: nobody caught it -> send it to the PC instead.
     */
    fun airGrab(fallbackToPcAfterMs: Long? = null) {
        if (!playback.state.value.isPlaying || airMine != null) return
        scope.launch {
            val controller = playback.controller()
            val state = playback.state.value
            val (index, positionSec) = withContext(Dispatchers.Main) { controller.currentMediaItemIndex to controller.currentPosition / 1000.0 }
            val snapshot = buildSnapshot(state.queue, index, positionSec, deviceName)?.copy(view = currentView()) ?: return@launch
            val id = java.util.UUID.randomUUID().toString()
            airMine = id
            // Instantly: the art lifts off, and every phone and PC on the Wi-Fi hears about it.
            _transfers.tryEmit(Transfer.Lift(snapshot.track))
            context.vibrate(30)
            p2p.acquire()
            p2p.announceGrab(id, beacon.id, deviceName, snapshot)
            // And the PC, if there is one (same id), so it can pass it on to other PCs.
            launch(Dispatchers.IO) { runCatching { api.airGrab(AirGrabRequest(beacon.id, deviceName, "phone", snapshot, id)) } }
            val started = SystemClock.elapsedRealtime()
            try {
                while (airMine == id) {
                    delay(300)
                    val elapsed = SystemClock.elapsedRealtime() - started
                    val st = withTimeoutOrNull(1_000) { runCatching { withContext(Dispatchers.IO) { api.airStatus(id) } }.getOrNull() }
                    if (st?.status == "taken") { airMine = null; break } // the PC told us to pause too
                    val wait = fallbackToPcAfterMs
                    if (wait != null && elapsed > wait) {
                        airMine = null
                        runCatching { withContext(Dispatchers.IO) { api.airCancel(id) } }
                        p2p.announceTaken(id, null, AirP2P.PORT)
                        trigger("wave")
                        break
                    }
                    if (elapsed > 10_000 || st?.status == "cancelled" || st?.status == "expired") {
                        // Nobody caught it: it drops back here (it never stopped playing).
                        airMine = null
                        p2p.announceTaken(id, null, AirP2P.PORT)
                        _transfers.tryEmit(Transfer.ToPhone(snapshot.track))
                        break
                    }
                }
            } finally {
                p2p.release()
            }
        }
    }

    private val _airIncoming = MutableStateFlow<Track?>(null)
    /** A song grabbed on another device, in the air right now: it hovers at the top until it's caught here. */
    val airIncoming: StateFlow<Track?> = _airIncoming

    private fun watchIncoming() {
        scope.launch {
            p2p.heldFlow.collect { h ->
                if (h == null || h.fromId == beacon.id) { _airIncoming.value = null; return@collect }
                _airIncoming.value = h.snapshot.track
                // Get it ready now so a drop here starts at once.
                launch(Dispatchers.IO) { runCatching { direct.stream(h.snapshot.track.id, settings.current.lowQualityStreaming) } }
                val left = h.until - SystemClock.elapsedRealtime()
                launch { delay(left.coerceAtLeast(0)); if (p2p.held?.id == h.id && SystemClock.elapsedRealtime() >= h.until) _airIncoming.value = null }
            }
        }
    }

    /** Over the Wi-Fi: the song this phone grabbed landed somewhere: stop here. */
    private fun onAirTaken(id: String) {
        if (id != airMine) return
        airMine = null
        scope.launch(Dispatchers.Main) { runCatching { playback.controller().pause() } }
    }

    /**
     * Drop (fist -> open hand, or a wave): take the song that's in the air and play it here, then tell
     * the source to stop. Opening your hand where you grabbed it puts it back. Returns false when
     * nothing is in the air.
     */
    suspend fun airDrop(handSize: Float = 0.15f): Boolean {
        // If other devices also saw the hand open, the closest one (bigger hand) catches it.
        val itemId = airMine ?: p2p.latest()?.id
        if (itemId != null) {
            p2p.claim(itemId, beacon.id, handSize)
            delay(CLAIM_MS)
            val w = p2p.winner(itemId)
            if (w != null && w != beacon.id) return true // another device is closer: it catches the song
        }
        val mine = airMine
        if (mine != null) {
            airMine = null
            p2p.announceTaken(mine, null, AirP2P.PORT)
            scope.launch(Dispatchers.IO) { runCatching { api.airCancel(mine) } }
            playback.state.value.current?.let { _transfers.tryEmit(Transfer.ToPhone(it)) }
            return true
        }
        // Heard straight over the Wi-Fi (another phone, or a PC): no PC needed, nothing to wait for.
        p2p.latest()?.let { h ->
            val snap = h.snapshot
            val position = snap.position + (SystemClock.elapsedRealtime() - h.receivedAt) / 1000.0
            p2p.announceTaken(h.id, h.address, h.port)
            scope.launch(Dispatchers.IO) { runCatching { api.airLanded(h.id) } }
            stopRemote()
            val queue = snap.queue.ifEmpty { listOf(snap.track) }
            val index = queue.indexOfFirst { it.id == snap.track.id }.coerceAtLeast(0)
            _transfers.tryEmit(Transfer.ToPhone(snap.track))
            context.vibrate(25)
            applyView(snap.view)
            playback.playAndAwait(queue, index, ((position + START_LATENCY_SEC) * 1000).toLong())
            return true
        }
        val res = withTimeoutOrNull(2_500) {
            runCatching { withContext(Dispatchers.IO) { api.airDrop(AirDropRequest(beacon.id, deviceName)) } }.getOrNull()
        } ?: return false
        val item = res.body()?.item?.takeIf { res.isSuccessful } ?: return false
        val snap = item.snapshot ?: return false
        stopRemote()
        val queue = snap.queue.ifEmpty { listOf(snap.track) }
        val index = queue.indexOfFirst { it.id == snap.track.id }.coerceAtLeast(0)
        _transfers.tryEmit(Transfer.ToPhone(snap.track))
        context.vibrate(25)
        applyView(snap.view)
        playback.playAndAwait(queue, index, ((snap.position + START_LATENCY_SEC) * 1000).toLong())
        runCatching { withContext(Dispatchers.IO) { api.airLanded(item.id) } }
        return true
    }

    /** From the camera: grab or drop. */
    fun onAirGesture(grab: Boolean, handSize: Float = 0.15f) {
        if (grab) airGrab() else scope.launch { airDrop(handSize) }
    }

    /**
     * "Wave over phone" (works in the dark). Playing: lift it into the air for another phone to catch
     * (wave over that phone), or straight to the PC when there's no other phone around (as before).
     * Not playing: catch what's in the air, else bring the PC's music here (as before).
     */
    fun onWave() {
        scope.launch {
            if (playback.state.value.isPlaying) {
                val otherPhones = devices.value.any { it.type == "phone" && it.online }
                if (otherPhones) airGrab(fallbackToPcAfterMs = 8_000) else trigger("wave")
            } else {
                if (!airDrop(handSize = 0.9f)) trigger("wave")
            }
        }
    }

    /** A request timed out: the saved PC address may be stale, so look for the PC again in the background. */
    private fun reconnectSoon() {
        scope.launch { runCatching { locator.ensure(allowScan = true) } }
    }

    /** Music arrived from another device: play the "drops in" animation. */
    fun announceArrival(track: Track) {
        _transfers.tryEmit(Transfer.ToPhone(track))
        context.vibrate(20)
    }

    companion object {
        private const val TAG = "GhosttunesHandoff"
        const val DEBOUNCE_MS = 2_000L
        const val PUSH_TIMEOUT_MS = 38_000L // a new song can take ~20 s to start on slow Wi-Fi; the phone plays on meanwhile
        /** Longest any single transfer request may take. */
        const val CALL_TIMEOUT_MS = 4_000L
        const val PULL_TIMEOUT_MS = 15_000L
        const val START_LATENCY_SEC = 0.35
        /** How long devices collect claims before the closest one catches a drop. */
        const val CLAIM_MS = 120L
        const val MAX_QUEUE = 300
        const val DESKTOP_OFFLINE = "Open Ghosttunes on your PC first."
        const val UNREACHABLE = "Can't reach your PC. Same Wi-Fi?"

        /**
         * Same shape as the desktop's snapshot, queue capped at 300 around the current track.
         * Tracks never carry device-local URLs (non-https artwork falls back to the video thumbnail).
         */
        fun buildSnapshot(queue: List<Track>, index: Int, positionSec: Double, deviceName: String): HandoffSnapshot? {
            if (queue.isEmpty() || index !in queue.indices) return null
            var list = queue
            var i = index
            if (list.size > MAX_QUEUE) {
                val start = (i - MAX_QUEUE / 2).coerceIn(0, list.size - MAX_QUEUE)
                list = list.subList(start, start + MAX_QUEUE)
                i -= start
            }
            val clean = list.map(::sanitize)
            return HandoffSnapshot(clean[i], clean, i, positionSec.coerceAtLeast(0.0), true, deviceName)
        }

        /** Song length in seconds; "3:43" when the number is missing. */
        fun lengthOf(t: Track): Double {
            if (t.durationSeconds > 0) return t.durationSeconds.toDouble()
            val parts = t.duration.split(':').mapNotNull { it.trim().toIntOrNull() }
            return if (parts.isEmpty() || parts.size != t.duration.split(':').size) 0.0 else parts.fold(0) { acc, p -> acc * 60 + p }.toDouble()
        }

        fun sanitize(t: Track): Track {
            val art = t.thumbnail.takeIf { it.startsWith("https://") }
                ?: if (Regex("^[\\w-]{11}$").matches(t.id)) "https://i.ytimg.com/vi/${t.id}/hqdefault.jpg" else ""
            return t.copy(thumbnail = art, artist_thumbnail = t.artist_thumbnail?.takeIf { it.startsWith("https://") })
        }
    }
}
