package io.github.sirruf.ember.tools

import io.github.sirruf.ember.ui.t
import io.github.sirruf.ember.mesh.MeshState
import io.github.sirruf.ember.mesh.MsgStatus
import io.github.sirruf.ember.ui.distBearing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** What the assistant's MESH tools reach on the device. */
interface MeshLink {
    fun state(): MeshState
    fun linked(): Boolean
    /** Sends; true — on its way. */
    fun send(key: String, text: String): Boolean
}

/** mesh_read, mesh_nodes, mesh_send (server/r1server/chat.py MESH_TOOLS). Answers are short Russian text for the model. */
object MeshTools {
    private val hm = DateTimeFormatter.ofPattern("HH:mm")

    fun run(name: String, args: org.json.JSONObject, m: MeshLink, zone: ZoneId = ZoneId.systemDefault()): String =
        call(name, { k -> args.optString(k, "") }, { k, d -> args.optInt(k, d) }, m, zone)

    /** [str]/[int] read the arguments (kept apart from org.json so it is tested on the JVM). */
    internal fun call(name: String, str: (String) -> String, int: (String, Int) -> Int, m: MeshLink, zone: ZoneId = ZoneId.systemDefault()): String {
        val s = m.state()
        return when (name) {
            "mesh_read" -> {
                val chat = str("chat").trim()
                val key = if (chat.isEmpty()) null else resolve(s, chat) ?: return t("meshtools.no_such_channel_or", "chat" to chat)
                val limit = int("limit", 10).coerceIn(1, 20)
                val list = s.messages.filter { key == null || it.key == key }.takeLast(limit)
                if (list.isEmpty()) return t("meshtools.no_messages")
                list.joinToString("\n") { msg ->
                    val at = Instant.ofEpochMilli(msg.at).atZone(zone).format(hm)
                    val who = if (msg.mine) "я (" + when (msg.status) {
                        MsgStatus.Delivered -> "доставлено"; MsgStatus.Failed -> "не ушло"; else -> "отправлено" } + ")"
                    else s.nodes[msg.from]?.let { "${it.label} (${it.name})" } ?: "!%08x".format(msg.from)
                    "[${s.title(msg.key)}] $at $who: ${msg.text}"
                }
            }
            "mesh_nodes" -> {
                val me = s.me
                val list = s.recent.take(15)
                if (list.isEmpty()) return t("meshtools.nobody_heard_in_a")
                list.joinToString("\n") { n ->
                    val db = if (me?.lat != null && me.lon != null && n.lat != null && n.lon != null) distBearing(me.lat, me.lon, n.lat, n.lon) else null
                    val ago = ((System.currentTimeMillis() / 1000 - n.lastHeard) / 60).coerceAtLeast(0)
                    listOfNotNull("${n.label} (${n.name})", db?.let { "${(it.first / 100).roundToInt() / 10.0} км, азимут ${it.second}°" },
                        n.hops?.let { if (it == 0) "напрямую" else "$it хоп." }, n.battery?.let { "заряд $it%" }, "слышали $ago мин назад").joinToString(", ")
                }
            }
            "mesh_send" -> {
                val text = str("text").trim()
                val to = str("to").trim()
                if (text.isEmpty()) return t("meshtools.error_empty_text")
                if (text.toByteArray().size > 200) return t("meshtools.error_over_200_bytes")
                val key = resolve(s, to) ?: return t("meshtools.no_such_channel_or_2", "to" to to)
                if (!m.linked()) return t("meshtools.the_mesh_node_is")
                if (m.send(key, text)) t("meshtools.sent_to", "key" to s.title(key)) else t("meshtools.not_sent")
            }
            else -> t("common.error_no_such_tool")
        }
    }

    /** «LongFast», «#1», «VRN1», «Ворон», «!a1b2c3d4» → «c:0», «d:<num>». */
    internal fun resolve(s: MeshState, q: String): String? {
        val t = q.trim().removePrefix("#").lowercase()
        if (t.isEmpty()) return "c:" + (s.channels.firstOrNull { it.primary }?.index ?: 0)
        s.channels.firstOrNull { s.channelName(it.index).lowercase() == t || it.index.toString() == t }?.let { return "c:${it.index}" }
        if (s.channels.isEmpty() && t == s.preset.lowercase()) return "c:0"
        val nodes = s.nodes.values.filter { it.num != s.myNum }
        return (nodes.firstOrNull { it.label.lowercase() == t || it.id.lowercase() == t || it.id.lowercase() == "!$t" }
            ?: nodes.firstOrNull { it.longName.lowercase() == t }
            ?: nodes.firstOrNull { it.longName.lowercase().startsWith(t) })?.let { "d:${it.num}" }
    }
}
