package io.github.sirruf.ember.mesh

import android.content.Context
import android.util.Log
import io.github.sirruf.ember.accessory.GattLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.random.Random

enum class MsgStatus { In, Sending, Sent, Delivered, Failed }

/** A text message. [key]: «c:0» — channel 0, «d:<num>» — direct with that node. */
data class MeshMsg(val key: String, val id: Long, val from: Long, val text: String, val at: Long, val status: MsgStatus, val hops: Int? = null) {
    val mine get() = status != MsgStatus.In
}

data class MeshState(
    val myNum: Long? = null,
    val nodes: Map<Long, MeshNode> = emptyMap(),
    val channels: List<MeshChannel> = emptyList(),
    val preset: String = "LongFast",
    val messages: List<MeshMsg> = emptyList(),
    /** Per conversation: the newest message seen (ms). */
    val read: Map<String, Long> = emptyMap(),
    /** The node has sent its whole configuration this session. */
    val ready: Boolean = false,
) {
    val me: MeshNode? get() = myNum?.let { nodes[it] }
    fun unread(key: String) = messages.count { it.key == key && !it.mine && it.at > (read[key] ?: 0) }
    val unreadTotal: Int get() = messages.count { !it.mine && it.at > (read[it.key] ?: 0) }
    /** A DM, a group channel or a named primary one: worth a sound. The default primary (LongFast and the like) is the public crowd. */
    fun personal(m: MeshMsg): Boolean = !m.key.startsWith("c:") ||
        channels.firstOrNull { "c:${it.index}" == m.key }?.let { !it.primary || (it.name.isNotBlank() && !it.name.equals(preset, true)) } ?: false

    fun channelName(index: Int): String = channels.firstOrNull { it.index == index }?.name?.ifBlank { null }
        ?: if (channels.firstOrNull { it.index == index }?.primary != false) preset else "#$index"
    fun title(key: String): String = if (key.startsWith("c:")) channelName(key.drop(2).toInt()) else nodes[key.drop(2).toLong()]?.name ?: key.drop(2)
    /** Others heard in the last day (the node's list keeps weeks of them). */
    val recent: List<MeshNode> get() = (System.currentTimeMillis() / 1000 - 24 * 3600).let { since -> others.filter { it.lastHeard >= since } }
    /** Others heard on the mesh, newest first. */
    val others: List<MeshNode> get() = nodes.values.filter { it.num != myNum }.sortedByDescending { it.lastHeard }
    /** Channels first (their index order), then direct conversations, newest first. */
    val directs: List<Long> get() = messages.filter { it.key.startsWith("d:") }.groupBy { it.key }
        .entries.sortedByDescending { e -> e.value.maxOf { it.at } }.map { it.key.drop(2).toLong() }
}

/**
 * EMBER's own Meshtastic client over BLE (no code from the official apps): downloads the node's configuration
 * (want_config_id, then FromRadio until empty), keeps nodes, channels and text messages, sends text and position.
 * Messages and nodes are kept on the R1 (files/mesh.json).
 */
class MeshClient(context: Context, private val scope: CoroutineScope) {
    private val file = File(context.filesDir, "mesh.json")
    private val _state = MutableStateFlow(load())
    val state: StateFlow<MeshState> = _state.asStateFlow()
    /** A new text for us (to show a flash): (title, message). */
    var onText: ((String, MeshMsg) -> Unit)? = null
    var onBattery: ((Int) -> Unit)? = null

    private var link: GattLink? = null
    private val drainLock = Mutex()
    private var saveJob: Job? = null

    /** A (re)connected node: ask for the configuration and read everything it has. */
    suspend fun session(l: GattLink) {
        link = l
        _state.update { it.copy(ready = false) }
        l.mtu(512)
        if (!l.has(SERVICE)) { Log.w(TAG, "no Meshtastic service"); return }
        l.notify(SERVICE, FROMNUM)
        l.write(SERVICE, TORADIO, MeshCodec.wantConfig(Random.nextLong(1, 0x7FFFFFFF)))
        drain()
        // Notifications say when there is more; a slow poll covers a missed one.
        while (true) { delay(60_000); drain() }
    }

    fun onNotify(uuid: UUID, @Suppress("UNUSED_PARAMETER") v: ByteArray) { if (uuid == FROMNUM) scope.launch { drain() } }

    fun detach() { link = null; _state.update { it.copy(ready = false) } }

    private suspend fun drain() = drainLock.withLock {
        val l = link ?: return@withLock
        repeat(2000) {
            val b = l.read(SERVICE, FROMRADIO) ?: return@withLock
            if (b.isEmpty()) return@withLock
            runCatching { handle(MeshCodec.fromRadio(b)) }.onFailure { Log.w(TAG, "bad FromRadio ${b.size} B: ${it.message} ${b.joinToString("") { x -> "%02x".format(x) }}") }
        }
    }

    private fun handle(f: FromRadio) {
        when (f) {
            is FromRadio.MyInfo -> _state.update { it.copy(myNum = f.num) }
            is FromRadio.Node -> upsert(f.node.num) { old -> f.node.copy(lastHeard = maxOf(f.node.lastHeard, old?.lastHeard ?: 0)) }
            is FromRadio.Channel -> _state.update { s -> s.copy(channels = (s.channels.filter { it.index != f.index } + listOfNotNull(f.channel)).sortedBy { it.index }) }
            is FromRadio.Preset -> _state.update { it.copy(preset = f.name) }
            is FromRadio.ConfigComplete -> { _state.update { it.copy(ready = true) }; batteryOfMe(); save() }
            is FromRadio.Packet -> packet(f.p)
            FromRadio.Rebooted -> scope.launch { link?.write(SERVICE, TORADIO, MeshCodec.wantConfig(Random.nextLong(1, 0x7FFFFFFF))) }
            FromRadio.Other -> Unit
        }
    }

    private fun packet(p: MeshPacket) {
        val now = System.currentTimeMillis()
        val me = _state.value.myNum
        if (p.from != me && p.from != 0L) upsert(p.from) { (it ?: MeshNode(p.from)).copy(lastHeard = now / 1000, snr = p.snr ?: it?.snr, hops = p.hops ?: it?.hops) }
        when (p.port) {
            MeshCodec.PORT_TEXT -> {
                if (p.from == me) return
                val key = if (p.to == MeshCodec.BROADCAST) "c:${p.channel}" else "d:${p.from}"
                if (_state.value.messages.any { it.id == p.id && it.from == p.from }) return
                val m = MeshMsg(key, p.id, p.from, String(p.payload, Charsets.UTF_8), now, MsgStatus.In, p.hops)
                _state.update { it.copy(messages = (it.messages + m).takeLast(MAX_MSGS)) }
                onText?.invoke(_state.value.nodes[p.from]?.label ?: "!%08x".format(p.from), m)
                save()
            }
            MeshCodec.PORT_POSITION -> { upsert(p.from) { MeshCodec.withPosition(it ?: MeshNode(p.from), p.payload) }; save() }
            MeshCodec.PORT_NODEINFO -> { upsert(p.from) { MeshCodec.withUser(it ?: MeshNode(p.from), p.payload) }; save() }
            MeshCodec.PORT_TELEMETRY -> MeshCodec.telemetryBattery(p.payload)?.let { b ->
                upsert(p.from) { (it ?: MeshNode(p.from)).copy(battery = b) }
                if (p.from == me) onBattery?.invoke(b)
            }
            MeshCodec.PORT_ROUTING -> if (p.requestId != 0L) {
                val err = MeshCodec.routingError(p.payload)
                _state.update { s ->
                    s.copy(messages = s.messages.map { m ->
                        if (!m.mine || m.id != p.requestId) m
                        else when {
                            m.status == MsgStatus.Delivered -> m
                            err != 0 -> m.copy(status = MsgStatus.Failed)
                            // Channel: our node heard a neighbour pass it on (implicit ack) — it is out on the mesh.
                            m.key.startsWith("c:") -> m.copy(status = MsgStatus.Delivered)
                            // Direct: only the addressee's own ack counts; a relay's is «sent».
                            p.from == m.key.drop(2).toLong() -> m.copy(status = MsgStatus.Delivered)
                            else -> m.copy(status = MsgStatus.Sent)
                        }
                    })
                }
                save()
            }
        }
    }

    private fun batteryOfMe() { _state.value.me?.battery?.let { onBattery?.invoke(it) } }

    private fun upsert(num: Long, f: (MeshNode?) -> MeshNode) = _state.update { s -> s.copy(nodes = s.nodes + (num to f(s.nodes[num]))) }

    /** Text to a conversation; false — too long or no link. */
    fun sendText(key: String, text: String): Boolean {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return false
        val id = Random.nextLong(1, 0x7FFFFFFF)
        val to = if (key.startsWith("c:")) MeshCodec.BROADCAST else key.drop(2).toLong()
        val ch = if (key.startsWith("c:")) key.drop(2).toInt() else 0
        val m = MeshMsg(key, id, _state.value.myNum ?: 0, text, System.currentTimeMillis(), MsgStatus.Sending)
        _state.update { it.copy(messages = (it.messages + m).takeLast(MAX_MSGS), read = it.read + (key to m.at)) }
        val l = link
        scope.launch {
            val ok = l?.write(SERVICE, TORADIO, MeshCodec.packet(to, ch, id, MeshCodec.PORT_TEXT, bytes, wantAck = true)) == true
            if (!ok) _state.update { s -> s.copy(messages = s.messages.map { if (it.id == id && it.mine) it.copy(status = MsgStatus.Failed) else it }) }
            save()
        }
        return true
    }

    /** Our position to the primary channel (the node shares it like its own GPS fix). */
    fun sendPosition(lat: Double, lon: Double, alt: Int?): Boolean {
        val l = link ?: return false
        val payload = MeshCodec.position(lat, lon, alt, System.currentTimeMillis() / 1000)
        _state.value.myNum?.let { me -> upsert(me) { (it ?: MeshNode(me)).copy(lat = lat, lon = lon, alt = alt) } }
        scope.launch { l.write(SERVICE, TORADIO, MeshCodec.packet(MeshCodec.BROADCAST, 0, Random.nextLong(1, 0x7FFFFFFF), MeshCodec.PORT_POSITION, payload, wantAck = false)) }
        return true
    }

    /**
     * Channels from a share link onto our node, each into a free secondary slot (1–7); a name already there is
     * skipped. Returns the names added, or null when there is no link. The node then sends its channels again.
     */
    fun addChannels(shared: List<MeshCodec.SharedChannel>): List<String>? {
        val l = link ?: return null
        val me = _state.value.myNum ?: return null
        val have = _state.value.channels
        val free = (1..7).filter { i -> have.none { it.index == i } }.toMutableList()
        val added = mutableListOf<String>()
        val writes = mutableListOf<ByteArray>()
        for (c in shared) {
            if (have.any { it.name.equals(c.name, ignoreCase = true) } || free.isEmpty()) continue
            val i = free.removeAt(0)
            writes += MeshCodec.setChannel(me, i, c.settings, Random.nextLong(1, 0x7FFFFFFF))
            added += c.name
        }
        if (writes.isEmpty()) return added
        scope.launch {
            writes.forEach { l.write(SERVICE, TORADIO, it); kotlinx.coroutines.delay(400) }
            kotlinx.coroutines.delay(1500)
            l.write(SERVICE, TORADIO, MeshCodec.wantConfig(Random.nextLong(1, 0x7FFFFFFF)))
        }
        return added
    }

    fun markRead(key: String) {
        val last = _state.value.messages.filter { it.key == key }.maxOfOrNull { it.at } ?: return
        if ((_state.value.read[key] ?: 0) >= last) return
        _state.update { it.copy(read = it.read + (key to last)) }
        save()
    }

    /** Forget everything (the node was forgotten). */
    fun clear() { _state.value = MeshState(); file.delete() }

    // ---- Keeping ----

    private fun save() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(1_000)
            val s = _state.value
            val o = JSONObject().put("myNum", s.myNum ?: 0).put("preset", s.preset)
                .put("channels", JSONArray(s.channels.map { JSONObject().put("i", it.index).put("n", it.name).put("p", it.primary) }))
                .put("nodes", JSONArray(s.nodes.values.sortedByDescending { it.lastHeard }.take(MAX_NODES).map { n ->
                    JSONObject().put("num", n.num).put("id", n.id).put("ln", n.longName).put("sn", n.shortName).put("heard", n.lastHeard)
                        .apply { n.lat?.let { put("lat", it) }; n.lon?.let { put("lon", it) }; n.alt?.let { put("alt", it) }
                            n.snr?.let { put("snr", it.toDouble()) }; n.hops?.let { put("hops", it) }; n.battery?.let { put("bat", it) } }
                }))
                .put("messages", JSONArray(s.messages.map { m ->
                    JSONObject().put("k", m.key).put("id", m.id).put("f", m.from).put("t", m.text).put("at", m.at).put("s", m.status.name).apply { m.hops?.let { put("h", it) } }
                }))
                .put("read", JSONObject(s.read.mapValues { it.value }))
            runCatching { File(file.path + ".tmp").apply { writeText(o.toString()) }.renameTo(file) }
        }
    }

    private fun load(): MeshState = runCatching {
        val o = JSONObject(file.readText())
        val a = o.getJSONArray("nodes"); val c = o.getJSONArray("channels"); val m = o.getJSONArray("messages"); val r = o.getJSONObject("read")
        MeshState(
            myNum = o.optLong("myNum").takeIf { it != 0L }, preset = o.optString("preset", "LongFast"),
            channels = (0 until c.length()).map { c.getJSONObject(it).let { x -> MeshChannel(x.getInt("i"), x.getString("n"), x.getBoolean("p")) } },
            nodes = (0 until a.length()).associate { i -> a.getJSONObject(i).let { x ->
                x.getLong("num") to MeshNode(x.getLong("num"), x.getString("id"), x.optString("ln"), x.optString("sn"),
                    x.optDouble("lat").takeIf { !it.isNaN() }, x.optDouble("lon").takeIf { !it.isNaN() }, if (x.has("alt")) x.getInt("alt") else null,
                    x.optLong("heard"), if (x.has("snr")) x.getDouble("snr").toFloat() else null, if (x.has("hops")) x.getInt("hops") else null,
                    if (x.has("bat")) x.getInt("bat") else null)
            } },
            messages = (0 until m.length()).map { i -> m.getJSONObject(i).let { x ->
                // A send that never got an answer before the R1 restarted stays «sent».
                val st = MsgStatus.valueOf(x.getString("s")).let { if (it == MsgStatus.Sending) MsgStatus.Sent else it }
                MeshMsg(x.getString("k"), x.getLong("id"), x.getLong("f"), x.getString("t"), x.getLong("at"), st, if (x.has("h")) x.getInt("h") else null)
            } },
            read = r.keys().asSequence().associateWith { r.getLong(it) },
        )
    }.getOrDefault(MeshState())

    companion object {
        private const val TAG = "EmberMesh"
        const val MAX_BYTES = 200
        private const val MAX_MSGS = 500
        private const val MAX_NODES = 200
        val SERVICE: UUID = UUID.fromString("6ba1b218-15a8-461f-9fa8-5dcae273eafd")
        val TORADIO: UUID = UUID.fromString("f75c76d2-129e-4dad-a1dd-7866124401e7")
        val FROMRADIO: UUID = UUID.fromString("2c55e69e-4993-11ed-b878-0242ac120002")
        val FROMNUM: UUID = UUID.fromString("ed9da18c-a800-4f66-a670-aa7547e34453")
    }
}
