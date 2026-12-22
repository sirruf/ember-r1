package io.github.sirruf.ember.netrunner

import io.github.sirruf.ember.ui.t
import java.util.UUID

/**
 * Item trackers by what they advertise (the way tracker-detection apps tell them apart):
 * - Apple «Локатор» (Find My, offline finding): manufacturer 0x004C, type 0x12. Payload length 25 — the tag is away
 *   from its owner (it carries its whole key), 2 — the owner's phone is near. Bits 4–5 of the status byte: 1 AirTag,
 *   2 a Find My accessory of another maker, 3 AirPods, 0 an Apple device itself.
 * - Apple proximity pairing (type 0x07): AirPods and Beats.
 * - Samsung SmartTag: service data 0xFD5A. Tile: service 0xFEED / 0xFEEC. Google «Find Hub» trackers: service data
 *   0xFEAA with frame 0x40/0x41.
 */
object Trackers {
    /** [tag]: an item tracker (pinned to the top); an Apple phone, Mac or AirPods in Find My is only labelled. */
    data class Tracker(val name: String, val detail: String, val away: Boolean = false, val tag: Boolean = true)

    private fun uuid16(x: Int): UUID = UUID.fromString(String.format("0000%04x-0000-1000-8000-00805f9b34fb", x))
    private val SMARTTAG = uuid16(0xFD5A)
    private val TILE = setOf(uuid16(0xFEED), uuid16(0xFEEC))
    private val EDDYSTONE = uuid16(0xFEAA)

    fun of(apple: ByteArray?, serviceData: Map<UUID, ByteArray>?, services: List<UUID>?): Tracker? {
        if (apple != null && apple.size >= 2) {
            val type = apple[0].toInt() and 0xff
            val len = apple[1].toInt() and 0xff
            if (type == 0x12) {
                val away = len >= 0x19
                val kind = if (apple.size >= 3) (apple[2].toInt() shr 4) and 0x3 else -1
                val name = when (kind) {
                    1 -> "AirTag"
                    2 -> t("trackers.find_my_tag")
                    3 -> "AirPods"
                    else -> t("trackers.apple_device")
                }
                // An Apple device or AirPods away from the owner may well be lost: that one is pinned too.
                return Tracker(name, if (away) t("trackers.away_from_owner") else t("trackers.owner_near"), away, tag = kind == 1 || kind == 2 || away)
            }
            if (type == 0x07) return Tracker("AirPods / Beats", t("trackers.apple_headphones"), tag = false)
        }
        if (serviceData?.containsKey(SMARTTAG) == true) return Tracker("Galaxy SmartTag", t("trackers.samsung_tag"))
        if (services?.any { it in TILE } == true || serviceData?.keys?.any { it in TILE } == true) return Tracker("Tile", t("trackers.tile_tag"))
        serviceData?.get(EDDYSTONE)?.let { d -> if (d.isNotEmpty() && (d[0].toInt() and 0xff) in 0x40..0x41) return Tracker(t("trackers.google_tag"), t("trackers.find_hub_network")) }
        return null
    }
}
