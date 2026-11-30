package com.ghosttunes.mobile.handoff

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.util.Log
import com.ghosttunes.mobile.data.model.HandoffSnapshot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.thread

/**
 * Air transfer straight over the Wi-Fi (UDP 3003), so phones pass songs to each other with no PC in
 * between. Same messages as the PC (serverAir.js):
 *   {t:"air-grab", item:{id, from, snapshot, expiresInMs}}  something was grabbed
 *   {t:"air-taken", id}                                     it landed: whoever grabbed it stops
 * Listens only while the app is on screen, or while this phone has a song in the air.
 */
@Singleton
class AirP2P @Inject constructor(private val context: Context) {
    data class Held(val id: String, val fromName: String, val fromId: String, val snapshot: HandoffSnapshot, val address: InetAddress, val port: Int, val receivedAt: Long, val until: Long)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val users = AtomicInteger(0)
    @Volatile private var socket: DatagramSocket? = null
    private var lock: WifiManager.MulticastLock? = null

    private val _held = kotlinx.coroutines.flow.MutableStateFlow<Held?>(null)
    /** The latest song in the air from another device (heard over the Wi-Fi). */
    val heldFlow: kotlinx.coroutines.flow.StateFlow<Held?> = _held
    var held: Held?
        get() = _held.value
        private set(v) { _held.value = v }
    var onTaken: (String) -> Unit = {}
    /** Another device is playing this song (get it ready here). */
    var onNowPlaying: (String) -> Unit = {}
    var myId: () -> String = { "" }

    fun latest(): Held? = held?.takeIf { SystemClock.elapsedRealtime() < it.until && it.fromId != myId() }

    @Synchronized fun acquire() {
        users.incrementAndGet()
        if (socket != null) return
        runCatching {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            lock = wifi.createMulticastLock("ghosttunes-air").apply { setReferenceCounted(false); acquire() }
        }
        val s = runCatching {
            DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(PORT)) }
        }.getOrElse { Log.w(TAG, "can't listen on $PORT: ${it.message}"); return }
        socket = s
        thread(name = "air-p2p", isDaemon = true) {
            val buf = ByteArray(64 * 1024)
            while (!s.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                try { s.receive(p) } catch (_: Exception) { break }
                handle(String(p.data, 0, p.length), p.address, p.port)
            }
        }
    }

    @Synchronized fun release() {
        if (users.decrementAndGet() > 0) return
        users.set(0)
        runCatching { socket?.close() }
        socket = null
        runCatching { lock?.release() }
        lock = null
    }

    private fun handle(text: String, from: InetAddress, port: Int) {
        val msg = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        when (msg["t"]?.jsonPrimitive?.content) {
            "air-grab" -> {
                val item = msg["item"]?.jsonObject ?: return
                val id = item["id"]?.jsonPrimitive?.content ?: return
                val fromObj = item["from"]?.jsonObject
                val fromId = fromObj?.get("deviceId")?.jsonPrimitive?.content ?: ""
                if (fromId == myId()) return
                val snap = runCatching { json.decodeFromJsonElement(HandoffSnapshot.serializer(), item["snapshot"]!!) }.getOrNull() ?: return
                val ttl = item["expiresInMs"]?.jsonPrimitive?.long ?: 10_000L
                val now = SystemClock.elapsedRealtime()
                held = Held(id, fromObj?.get("name")?.jsonPrimitive?.content ?: "", fromId, snap, from, port, now, now + ttl.coerceAtMost(10_000L))
            }
            "air-np" -> {
                msg["id"]?.jsonPrimitive?.content?.let { onNowPlaying(it) }
            }
            "air-claim" -> {
                val id = msg["id"]?.jsonPrimitive?.content ?: return
                val key = msg["key"]?.jsonPrimitive?.content ?: return
                val score = msg["score"]?.jsonPrimitive?.content?.toFloatOrNull() ?: 0f
                addClaim(id, key, score)
            }
            "air-taken" -> {
                val id = msg["id"]?.jsonPrimitive?.content ?: return
                if (held?.id == id) held = null
                onTaken(id)
            }
        }
    }

    // ---- who caught it? Every device that saw the hand open claims it with how big the hand looked;
    // the biggest (closest) wins, ties to the lower id. All devices apply the same rule, so they agree.
    private val claims = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, Pair<Float, Long>>>()

    private fun addClaim(id: String, key: String, score: Float) {
        claims.getOrPut(id) { java.util.concurrent.ConcurrentHashMap() }[key] = score to SystemClock.elapsedRealtime()
        if (claims.size > 50) claims.keys.firstOrNull()?.let { claims.remove(it) }
    }

    /** Claim [id] for this phone (key) and tell everyone. */
    fun claim(id: String, key: String, score: Float) {
        addClaim(id, key, score)
        send(buildJsonObject { put("t", "air-claim"); put("id", id); put("key", key); put("score", score) }, null, PORT)
    }

    fun winner(id: String): String? {
        val now = SystemClock.elapsedRealtime()
        return claims[id]?.entries?.filter { now - it.value.second < 3_000 }
            ?.sortedWith(compareByDescending<Map.Entry<String, Pair<Float, Long>>> { it.value.first }.thenBy { it.key })
            ?.firstOrNull()?.key
    }

    /** Tell the other devices what this phone plays, so they have it ready before a grab. */
    fun announceNowPlaying(trackId: String) {
        send(buildJsonObject { put("t", "air-np"); put("id", trackId) }, null, PORT)
    }

    /** Tell the whole Wi-Fi this phone grabbed a song. */
    fun announceGrab(id: String, deviceId: String, name: String, snapshot: HandoffSnapshot) {
        val q = snapshot.queue
        val from = (snapshot.queueIndex - 5).coerceAtLeast(0)
        val slim = snapshot.copy(queue = q.drop(from).take(30), queueIndex = snapshot.queueIndex - from)
        val msg = buildJsonObject {
            put("t", "air-grab")
            put("item", buildJsonObject {
                put("id", id)
                put("from", buildJsonObject { put("deviceId", deviceId); put("name", name); put("type", "phone") })
                put("snapshot", json.encodeToJsonElement(slim))
                put("expiresInMs", 10_000)
            })
        }
        send(msg, null, PORT)
    }

    /** It landed here: tell the device it came from (directly, and the whole Wi-Fi to be sure). */
    fun announceTaken(id: String, to: InetAddress?, port: Int) {
        val msg = buildJsonObject { put("t", "air-taken"); put("id", id) }
        if (to != null) send(msg, to, port)
        send(msg, null, PORT)
        if (held?.id == id) held = null
    }

    private fun send(msg: JsonObject, to: InetAddress?, port: Int) {
        val bytes = msg.toString().toByteArray()
        thread(isDaemon = true) {
            runCatching {
                val s = socket ?: DatagramSocket().apply { broadcast = true }
                val targets = if (to != null) listOf(to) else broadcastTargets()
                repeat(if (to != null) 1 else 2) { targets.forEach { a -> runCatching { s.send(DatagramPacket(bytes, bytes.size, a, port)) } } }
                if (s !== socket) s.close()
            }
        }
    }

    private fun broadcastTargets(): List<InetAddress> = buildSet {
        add(InetAddress.getByName("255.255.255.255"))
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }.forEach { add(it) }
        }
    }.toList()

    companion object {
        const val PORT = 3003
        private const val TAG = "AirP2P"
    }
}
