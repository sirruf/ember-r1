package io.github.sirruf.ember.mesh

/** A Meshtastic node as EMBER keeps it. [num] — node number; [id] — «!a1b2c3d4»; position in degrees. */
data class MeshNode(
    val num: Long,
    val id: String = "!%08x".format(num),
    val longName: String = "",
    val shortName: String = "",
    val lat: Double? = null,
    val lon: Double? = null,
    val alt: Int? = null,
    val lastHeard: Long = 0,
    val snr: Float? = null,
    val hops: Int? = null,
    val battery: Int? = null,
) {
    /** Short name, or the id's tail when it has no letters (an emoji: our fonts have none). */
    val label: String get() = shortName.takeIf { n -> n.any { it.isLetterOrDigit() } } ?: id.takeLast(4)
    val name: String get() = longName.ifBlank { label }
}

data class MeshChannel(val index: Int, val name: String, val primary: Boolean)

/** One packet off the air (only what EMBER shows). */
data class MeshPacket(
    val from: Long, val to: Long, val channel: Int, val id: Long,
    val port: Int, val payload: ByteArray, val requestId: Long,
    val rxTime: Long, val snr: Float?, val hopStart: Int, val hopLimit: Int,
) {
    /** Hops it took: 0 — heard directly; null when the sender's firmware does not say. */
    val hops: Int? get() = if (hopStart > 0) (hopStart - hopLimit).coerceAtLeast(0) else null
}

sealed interface FromRadio {
    data class MyInfo(val num: Long) : FromRadio
    data class Node(val node: MeshNode) : FromRadio
    /** [channel] null — the slot [index] is off. */
    data class Channel(val index: Int, val channel: MeshChannel?) : FromRadio
    data class Packet(val p: MeshPacket) : FromRadio
    data class Preset(val name: String) : FromRadio
    data class ConfigComplete(val id: Long) : FromRadio
    data object Rebooted : FromRadio
    data object Other : FromRadio
}

/**
 * Meshtastic messages by their published field numbers (meshtastic/protobufs: mesh.proto, channel.proto,
 * config.proto). Only the fields EMBER needs; the rest are skipped.
 */
object MeshCodec {
    const val BROADCAST = 0xFFFFFFFFL
    const val PORT_TEXT = 1
    const val PORT_POSITION = 3
    const val PORT_NODEINFO = 4
    const val PORT_ROUTING = 5
    const val PORT_ADMIN = 6
    const val PORT_TELEMETRY = 67

    private val PRESETS = listOf("LongFast", "LongSlow", "VeryLongSlow", "MediumSlow", "MediumFast", "ShortSlow", "ShortFast", "LongModerate", "ShortTurbo")

    // ---- ToRadio ----

    fun wantConfig(id: Long): ByteArray = ProtoWriter().varint(3, id).toByteArray()

    /** A channel from a share link: its name and the ChannelSettings bytes as they came (key, ids, flags). */
    class SharedChannel(val name: String, val settings: ByteArray)

    /**
     * `https://meshtastic.org/e/#<base64url ChannelSet>` (also `/e/?add=true#…`): ChannelSet.settings (1) are
     * ChannelSettings, name in field 3. Channels without a name are the default public one — left out.
     */
    fun channelLink(url: String): List<SharedChannel>? {
        val m = Regex("^https?://(www\\.)?meshtastic\\.org/e/[^#]*#([A-Za-z0-9_\\-+/=]+)$").find(url.trim()) ?: return null
        val bytes = runCatching { java.util.Base64.getUrlDecoder().decode(m.groupValues[2].replace('+', '-').replace('/', '_').trimEnd('=')) }.getOrNull() ?: return null
        val out = mutableListOf<SharedChannel>()
        runCatching {
            ProtoReader(bytes).each { n, _ ->
                if (n != 1) return@each false
                val s = bytes()
                var name = ""
                ProtoReader(s).each { k, _ -> if (k == 3) { name = string(); true } else false }
                if (name.isNotBlank()) out += SharedChannel(name, s)
                true
            }
        }.getOrElse { return null }
        return out
    }

    /** AdminMessage.set_channel (33): [settings] as a secondary channel at [index], to our own node (ADMIN_APP 6). */
    fun setChannel(myNum: Long, index: Int, settings: ByteArray, id: Long): ByteArray {
        val channel = ProtoWriter().varint(1, index.toLong()).bytes(2, settings).varint(3, 2)
        val admin = ProtoWriter().message(33, channel).toByteArray()
        return packet(myNum, 0, id, PORT_ADMIN, admin, wantAck = true)
    }

    fun heartbeat(): ByteArray = ProtoWriter().bytes(7, ByteArray(0)).toByteArray()

    /** A packet from our node: text or position, to a channel ([to] = [BROADCAST]) or one node. */
    fun packet(to: Long, channel: Int, id: Long, port: Int, payload: ByteArray, wantAck: Boolean): ByteArray {
        val data = ProtoWriter().varint(1, port.toLong()).bytes(2, payload)
        val p = ProtoWriter().fixed32(2, to).varint(3, channel.toLong()).message(4, data).fixed32(6, id).bool(10, wantAck)
        return ProtoWriter().message(1, p).toByteArray()
    }

    fun position(lat: Double, lon: Double, alt: Int?, timeSec: Long): ByteArray = ProtoWriter().apply {
        fixed32(1, (lat * 1e7).toLong().toInt().toLong() and 0xFFFFFFFFL)
        fixed32(2, (lon * 1e7).toLong().toInt().toLong() and 0xFFFFFFFFL)
        if (alt != null) varint(3, alt.toLong())
        fixed32(4, timeSec)
    }.toByteArray()

    // ---- FromRadio ----

    fun fromRadio(b: ByteArray): FromRadio {
        var out: FromRadio = FromRadio.Other
        ProtoReader(b).each { n, w ->
            when (n) {
                2 -> { out = packetOf(bytes()) ?: FromRadio.Other; true }
                3 -> { out = FromRadio.MyInfo(myNum(bytes())); true }
                4 -> { out = FromRadio.Node(nodeInfo(bytes())); true }
                5 -> { out = presetOf(bytes()) ?: FromRadio.Other; true }
                7 -> { out = FromRadio.ConfigComplete(varint()); true }
                8 -> { varint(); out = FromRadio.Rebooted; true }
                10 -> { out = channel(bytes()); true }
                else -> false
            }
        }
        return out
    }

    private fun myNum(b: ByteArray): Long { var r = 0L; ProtoReader(b).each { n, _ -> if (n == 1) { r = varint(); true } else false }; return r }

    private fun nodeInfo(b: ByteArray): MeshNode {
        var node = MeshNode(0)
        var user: ByteArray? = null; var pos: ByteArray? = null; var metrics: ByteArray? = null
        ProtoReader(b).each { n, w ->
            when {
                n == 1 && w == 0 -> { node = node.copy(num = varint()); true }
                n == 2 -> { user = bytes(); true }
                n == 3 -> { pos = bytes(); true }
                n == 4 && w == 5 -> { node = node.copy(snr = float()); true }
                n == 5 && w == 5 -> { node = node.copy(lastHeard = fixed32()); true }
                n == 6 -> { metrics = bytes(); true }
                n == 9 && w == 0 -> { node = node.copy(hops = varint().toInt()); true }
                else -> false
            }
        }
        node = node.copy(id = "!%08x".format(node.num))
        user?.let { node = withUser(node, it) }
        pos?.let { node = withPosition(node, it) }
        metrics?.let { m -> ProtoReader(m).each { n, w -> if (n == 1 && w == 0) { node = node.copy(battery = varint().toInt().takeIf { it in 0..100 }); true } else false } }
        return node
    }

    fun withUser(node: MeshNode, b: ByteArray): MeshNode {
        var r = node
        ProtoReader(b).each { n, w ->
            when (n) {
                1 -> { r = r.copy(id = string()); true }
                2 -> { r = r.copy(longName = string()); true }
                3 -> { r = r.copy(shortName = string()); true }
                else -> false
            }
        }
        return r
    }

    fun withPosition(node: MeshNode, b: ByteArray): MeshNode {
        var lat: Int? = null; var lon: Int? = null; var alt: Int? = null
        ProtoReader(b).each { n, w ->
            when {
                n == 1 && w == 5 -> { lat = fixed32().toInt(); true }
                n == 2 && w == 5 -> { lon = fixed32().toInt(); true }
                n == 3 && w == 0 -> { alt = varint().toInt(); true }
                else -> false
            }
        }
        val la = lat; val lo = lon
        return if (la == null || lo == null || (la == 0 && lo == 0)) node.copy(alt = alt ?: node.alt)
        else node.copy(lat = la / 1e7, lon = lo / 1e7, alt = alt ?: node.alt)
    }

    /** DeviceMetrics inside a Telemetry packet: the battery. */
    fun telemetryBattery(b: ByteArray): Int? {
        var r: Int? = null
        ProtoReader(b).each { n, _ ->
            if (n == 2) { ProtoReader(bytes()).each { m, w -> if (m == 1 && w == 0) { r = varint().toInt().takeIf { it in 0..100 }; true } else false }; true } else false
        }
        return r
    }

    /** Routing reply: 0 — delivered, else the error reason. */
    fun routingError(b: ByteArray): Int {
        var r = 0
        ProtoReader(b).each { n, w -> if (n == 3 && w == 0) { r = varint().toInt(); true } else false }
        return r
    }

    private fun channel(b: ByteArray): FromRadio.Channel {
        var index = 0; var role = 0; var name = ""
        ProtoReader(b).each { n, w ->
            when (n) {
                1 -> { index = varint().toInt(); true }
                2 -> { ProtoReader(bytes()).each { m, _ -> if (m == 3) { name = string(); true } else false }; true }
                3 -> { role = varint().toInt(); true }
                else -> false
            }
        }
        return FromRadio.Channel(index, if (role == 0) null else MeshChannel(index, name, primary = role == 1))
    }

    /** Config.lora (6) → modem_preset (2): the name the primary channel goes by when it has none. */
    private fun presetOf(b: ByteArray): FromRadio? {
        var r: FromRadio? = null
        ProtoReader(b).each { n, _ ->
            if (n == 6) {
                var preset = 0
                ProtoReader(bytes()).each { m, w -> if (m == 2 && w == 0) { preset = varint().toInt(); true } else false }
                r = FromRadio.Preset(PRESETS.getOrElse(preset) { "LongFast" }); true
            } else false
        }
        return r
    }

    private fun packetOf(b: ByteArray): FromRadio? {
        var from = 0L; var to = 0L; var ch = 0; var id = 0L; var rx = 0L; var snr: Float? = null; var hs = 0; var hl = 0
        var data: ByteArray? = null
        ProtoReader(b).each { n, w ->
            when {
                n == 1 && w == 5 -> { from = fixed32(); true }
                n == 2 && w == 5 -> { to = fixed32(); true }
                n == 3 && w == 0 -> { ch = varint().toInt(); true }
                n == 4 -> { data = bytes(); true }
                n == 6 && w == 5 -> { id = fixed32(); true }
                n == 7 && w == 5 -> { rx = fixed32(); true }
                n == 8 && w == 5 -> { snr = float(); true }
                n == 9 && w == 0 -> { hl = varint().toInt(); true }
                n == 15 && w == 0 -> { hs = varint().toInt(); true }
                else -> false
            }
        }
        val d = data ?: return null // encrypted for someone else
        var port = 0; var payload = ByteArray(0); var req = 0L
        ProtoReader(d).each { n, w ->
            when {
                n == 1 && w == 0 -> { port = varint().toInt(); true }
                n == 2 -> { payload = bytes(); true }
                n == 6 && w == 5 -> { req = fixed32(); true }
                else -> false
            }
        }
        return FromRadio.Packet(MeshPacket(from, to, ch, id, port, payload, req, rx, snr, hs, hl))
    }
}
