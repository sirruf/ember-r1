package io.github.sirruf.ember

import io.github.sirruf.ember.accessory.AccKind
import io.github.sirruf.ember.app.DeckId
import io.github.sirruf.ember.app.Effect
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.input.R1Event
import io.github.sirruf.ember.input.SideButtonDetector
import io.github.sirruf.ember.mesh.MeshChannel
import io.github.sirruf.ember.mesh.MeshClient
import io.github.sirruf.ember.mesh.MeshMsg
import io.github.sirruf.ember.mesh.MeshNode
import io.github.sirruf.ember.mesh.MeshState
import io.github.sirruf.ember.mesh.MsgStatus
import io.github.sirruf.ember.mesh.Sos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class SosTest {
    private fun presses(d: SideButtonDetector, n: Int): List<R1Event> {
        val out = mutableListOf<R1Event>(); var t = 0L
        repeat(n) { out += d.onDown(t); out += d.onUp(t + 60); t += 180 }
        out += d.tick(t + 1000)
        return out
    }

    @Test fun tripleOnlyWhenAsked() {
        assertEquals(listOf(R1Event.Double), presses(SideButtonDetector(), 2))
        assertEquals(listOf(R1Event.Double), presses(SideButtonDetector().apply { triple = true }, 2)) // later, after the wait
        assertEquals(listOf(R1Event.Triple), presses(SideButtonDetector().apply { triple = true }, 3))
    }

    private val withMesh = reduce(UiState(), UiEvent.Deck(DeckId.of(false, setOf(AccKind.Mesh)))).first

    @Test fun tripleStartsCountdownOnlyWithANode() {
        assertFalse(reduce(UiState(), UiEvent.Hw(R1Event.Triple)).first.sos)
        assertTrue(reduce(withMesh, UiEvent.Hw(R1Event.Triple)).first.sos)
    }

    @Test fun anyButtonCancelsTheCountdown() {
        val s = reduce(withMesh, UiEvent.Hw(R1Event.Triple)).first
        for (e in listOf(R1Event.Press, R1Event.WheelUp, R1Event.Back, R1Event.LongStart)) {
            val (after, fx) = reduce(s, UiEvent.Hw(e))
            assertFalse(after.sos); assertTrue(fx.isEmpty())
        }
        // No «×3 — now»: six presses in a pocket must not send; the countdown runs on.
        val again = reduce(s, UiEvent.Hw(R1Event.Triple))
        assertTrue(again.first.sos); assertTrue(again.second.isEmpty())
        assertEquals(listOf(Effect.Sos), reduce(s, UiEvent.SosFire).second)
        assertTrue(reduce(withMesh, UiEvent.SosFire).second.isEmpty()) // no countdown, nothing goes
    }

    @Test fun touchCancelsTheCountdownAndDoesNotMoveTheScreenUnder() {
        val s = reduce(withMesh, UiEvent.Hw(R1Event.Triple)).first
        for (e in listOf(UiEvent.SosCancel, UiEvent.SwipeBack, UiEvent.SwipeDown, UiEvent.SwipeUp)) {
            val (after, fx) = reduce(s, e)
            assertFalse(after.sos); assertFalse(after.shade); assertEquals(s.screen, after.screen); assertTrue(fx.isEmpty())
        }
    }

    @Test fun tripleDropsARecordingAndTheShade() {
        val rec = withMesh.copy(screen = io.github.sirruf.ember.app.Screen.Chat, listen = io.github.sirruf.ember.app.ListenPhase.Recording(""))
        val (s, fx) = reduce(rec, UiEvent.Hw(R1Event.Triple))
        assertTrue(s.sos); assertEquals(null, s.listen); assertEquals(listOf<Effect>(Effect.CancelListening), fx)
        assertTrue(reduce(withMesh.copy(shade = true), UiEvent.Hw(R1Event.Triple)).first.let { it.sos && !it.shade })
    }

    @Test fun aRingDropsTheRecordingAndClosesTheShade() {
        val rec = withMesh.copy(screen = io.github.sirruf.ember.app.Screen.Chat, listen = io.github.sirruf.ember.app.ListenPhase.Recording("а"), shade = true)
        val (s, fx) = reduce(rec, UiEvent.Ring)
        assertEquals(null, s.listen); assertFalse(s.shade); assertEquals(listOf<Effect>(Effect.CancelListening), fx)
        // the release of that hold later does nothing
        assertTrue(reduce(s, UiEvent.Hw(R1Event.LongEnd)).second.isEmpty())
    }

    @Test fun falseAlarmFitsAPacket() {
        assertTrue(Sos.falseText("x".repeat(300), 0).toByteArray().size <= MeshClient.MAX_BYTES)
    }

    @Test fun textFitsAPacket() {
        val t = Sos.text("Ворон", 55.75120, 37.61840, 6, 64, 0, ZoneOffset.UTC)
        assertTrue(t, t.startsWith("SOS!") && "55.75120,37.61840" in t && t.toByteArray().size <= MeshClient.MAX_BYTES)
        assertTrue(Sos.text("x".repeat(300), null, null, null, null, 0).toByteArray().size <= MeshClient.MAX_BYTES)
    }

    @Test fun whatCountsAsAnAnswer() {
        val s = MeshState(myNum = 1, nodes = mapOf(1L to MeshNode(1, shortName = "VRN0", longName = "Ворон")),
            channels = listOf(MeshChannel(0, "", true), MeshChannel(1, "Поход", false)))
        fun m(key: String, text: String) = MeshMsg(key, 9, 2, text, 1, MsgStatus.In)
        assertTrue(Sos.isAnswer(s, m("d:2", "иду")))
        assertTrue(Sos.isAnswer(s, m("c:1", "где ты?")))
        assertTrue(Sos.isAnswer(s, m("c:0", "VRN0, видим тебя")))
        assertFalse(Sos.isAnswer(s, m("c:0", "доброе утро всем")))
        assertEquals(listOf("c:0", "c:1"), Sos.targets(s))
    }
}

class MeshToolsTest {
    private val s = MeshState(myNum = 1, nodes = mapOf(
        1L to MeshNode(1, shortName = "ebd8"), 2L to MeshNode(2, shortName = "VRN1", longName = "Ворон", lastHeard = System.currentTimeMillis() / 1000)),
        channels = listOf(MeshChannel(0, "", true), MeshChannel(1, "Поход", false)),
        messages = listOf(MeshMsg("c:0", 5, 2, "привет", 0, MsgStatus.In)))
    private var sent: Pair<String, String>? = null
    private val link = object : io.github.sirruf.ember.tools.MeshLink {
        override fun state() = s
        override fun linked() = true
        override fun send(key: String, text: String): Boolean { sent = key to text; return true }
    }
    private fun run(n: String, a: Map<String, String> = emptyMap()) =
        io.github.sirruf.ember.tools.MeshTools.call(n, { a[it] ?: "" }, { k, d -> a[k]?.toInt() ?: d }, link, ZoneOffset.UTC)

    @Test fun resolvesChannelsAndNodes() {
        assertEquals("c:0", io.github.sirruf.ember.tools.MeshTools.resolve(s, "longfast"))
        assertEquals("c:1", io.github.sirruf.ember.tools.MeshTools.resolve(s, "Поход"))
        assertEquals("d:2", io.github.sirruf.ember.tools.MeshTools.resolve(s, "ворон"))
        assertEquals("d:2", io.github.sirruf.ember.tools.MeshTools.resolve(s, "VRN1"))
        assertEquals(null, io.github.sirruf.ember.tools.MeshTools.resolve(s, "ebd8")) // that is us
    }

    @Test fun readNodesSend() {
        assertTrue(run("mesh_read").contains("[LongFast] 00:00 VRN1 (Ворон): привет"))
        assertTrue(run("mesh_nodes").startsWith("VRN1 (Ворон)"))
        assertEquals("отправлено в Ворон", run("mesh_send", mapOf("to" to "Ворон", "text" to "иду")))
        assertEquals("d:2" to "иду", sent)
        assertTrue(run("mesh_send", mapOf("to" to "Марс", "text" to "x")).startsWith("нет такого"))
    }
}

class MeshGateTest {
    @Test fun meshDoesNotOpenWithoutLink() {
        val home = reduce(UiState(), UiEvent.Deck(DeckId.of(false, setOf(io.github.sirruf.ember.accessory.AccKind.Mesh)))).first
        val blocked = reduce(home, UiEvent.MeshBlock("BLUETOOTH ВЫКЛЮЧЕН")).first
        val tried = reduce(blocked, UiEvent.TapDeck(DeckId.Mesh)).first
        assertEquals(io.github.sirruf.ember.app.Screen.Clock, tried.screen); assertEquals("BLUETOOTH ВЫКЛЮЧЕН", tried.flash)
        val open = reduce(reduce(blocked, UiEvent.MeshBlock(null)).first, UiEvent.TapDeck(DeckId.Mesh)).first
        assertEquals(io.github.sirruf.ember.app.Screen.Device(io.github.sirruf.ember.accessory.AccKind.Mesh), open.screen)
    }
}

class MeshSignalTest {
    @Test fun personalIsDmOrGroupNotPublic() {
        val s = MeshState(myNum = 1, channels = listOf(MeshChannel(0, "", true), MeshChannel(1, "Поход", false)))
        fun m(key: String) = MeshMsg(key, 1, 2, "x", 0, MsgStatus.In)
        assertEquals(false, s.personal(m("c:0")))
        assertEquals(true, s.personal(m("c:1")))
        assertEquals(true, s.personal(m("d:2")))
        assertEquals(true, MeshState(channels = listOf(MeshChannel(0, "Семья", true))).personal(m("c:0")))
    }
}

class ShadeLogTest {
    @Test fun notesGoToTheLogAndMeshOnesOpenTheirChat() {
        var s = reduce(UiState(), UiEvent.Note("Новый чат")).first
        assertEquals(0, s.log.size)
        s = reduce(s, UiEvent.Note("◆ Dyes: привет", log = true, mesh = "c:0", at = 1)).first
        s = reduce(s, UiEvent.Note("✓ MESH — НА ГЛАВНОМ", log = true, at = 2)).first
        assertEquals(listOf("✓ MESH — НА ГЛАВНОМ", "◆ Dyes: привет"), s.log.map { it.text })
        s = s.copy(shade = true)
        // The wheel down to the notifications row (after brightness, volume, Wi-Fi, no network, screen off), down to the MESH one, press — its chat.
        repeat(5) { s = reduce(s, UiEvent.Hw(R1Event.WheelDown)).first }
        assertEquals(io.github.sirruf.ember.app.ShadeRow.Log.ordinal, s.shadeIndex)
        s = reduce(s, UiEvent.Hw(R1Event.WheelDown)).first
        s = reduce(s, UiEvent.Hw(R1Event.Press)).first
        assertEquals(false, s.shade)
        assertEquals(io.github.sirruf.ember.app.MeshView.Chat("c:0"), s.mesh)
        assertEquals(io.github.sirruf.ember.app.Screen.Device(io.github.sirruf.ember.accessory.AccKind.Mesh), s.screen)
    }

    @Test fun logKeepsTwenty() {
        var s = UiState()
        repeat(25) { s = reduce(s, UiEvent.Note("n$it", log = true)).first }
        assertEquals(20, s.log.size); assertEquals("n24", s.log.first().text)
    }
}

class RadioGenresTest {
    private fun st(name: String, tags: String) = io.github.sirruf.ember.radio.Station(name, name, "http://x", tags = tags)

    @Test fun genreStationsBeforeTheMerelyTagged() {
        val list = listOf(st("Christmas FM", "christmas,holiday,pop,jazz"), st("Radio Swiss", "jazz,smooth"), st("Smooth Jazz", "lounge"))
        assertEquals(listOf("Smooth Jazz", "Radio Swiss", "Christmas FM"), io.github.sirruf.ember.radio.Genres.rank(list, "jazz").map { it.name })
    }

    @Test fun russianGenreGoesAsTheEnglishTag() {
        assertEquals("jazz", io.github.sirruf.ember.radio.Genres.tag("Джаз"))
        assertEquals("classical", io.github.sirruf.ember.radio.Genres.tag("классику"))
        assertEquals("europa plus", io.github.sirruf.ember.radio.Genres.tag("Europa Plus"))
    }
}

class OkTextTest {
    @Test fun okFitsAndSaysWhere() {
        val t = Sos.okText("Ворон", 55.7512, 37.6184, 6, 64, 0, ZoneOffset.UTC)
        assertTrue(t, t.contains("я в порядке") || t.contains("I'm OK"))
        assertTrue(t.contains("55.75120,37.61840"))
        assertTrue(t.toByteArray().size <= MeshClient.MAX_BYTES)
        assertFalse(Sos.okText("x".repeat(300), null, null, null, null, 0, ZoneOffset.UTC).toByteArray().size > MeshClient.MAX_BYTES)
    }
}

class TrackersTest {
    private fun b(vararg x: Int) = ByteArray(x.size) { x[it].toByte() }

    @Test fun airTagAwayAndNear() {
        val away = io.github.sirruf.ember.netrunner.Trackers.of(b(0x12, 0x19, 0x10) + ByteArray(24), null, null)!!
        assertEquals("AirTag", away.name); assertTrue(away.away)
        val near = io.github.sirruf.ember.netrunner.Trackers.of(b(0x12, 0x02, 0x10, 0x00), null, null)!!
        assertEquals("AirTag", near.name); assertFalse(near.away)
    }

    @Test fun othersAndNothing() {
        assertEquals("AirPods / Beats", io.github.sirruf.ember.netrunner.Trackers.of(b(0x07, 0x19, 0x01), null, null)!!.name)
        val tag = java.util.UUID.fromString("0000fd5a-0000-1000-8000-00805f9b34fb")
        assertEquals("Galaxy SmartTag", io.github.sirruf.ember.netrunner.Trackers.of(null, mapOf(tag to b(1)), null)!!.name)
        assertEquals(null, io.github.sirruf.ember.netrunner.Trackers.of(b(0x10, 0x05, 0x01), null, null)) // Apple «nearby», not a tracker
    }
}

class TrackerPinTest {
    private fun b(vararg x: Int) = ByteArray(x.size) { x[it].toByte() }
    @Test fun phonesAreLabelledNotPinned() {
        assertFalse(io.github.sirruf.ember.netrunner.Trackers.of(b(0x12, 0x02, 0x00, 0x00), null, null)!!.tag)
        assertTrue(io.github.sirruf.ember.netrunner.Trackers.of(b(0x12, 0x19, 0x00) + ByteArray(24), null, null)!!.tag) // lost iPhone
        assertTrue(io.github.sirruf.ember.netrunner.Trackers.of(b(0x12, 0x02, 0x20, 0x00), null, null)!!.tag)
    }
}

class QrActionTest {
    private fun link(vararg names: String): String {
        val set = io.github.sirruf.ember.mesh.ProtoWriter()
        set.message(1, io.github.sirruf.ember.mesh.ProtoWriter().bytes(2, byteArrayOf(1)))           // the default public one
        names.forEach { set.message(1, io.github.sirruf.ember.mesh.ProtoWriter().bytes(2, ByteArray(16) { 7 }).string(3, it)) }
        return "https://meshtastic.org/e/#" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(set.toByteArray())
    }

    @Test fun kinds() {
        assertTrue(io.github.sirruf.ember.qr.QrAction.of("WIFI:T:WPA;S:Home;P:secret123;;") is io.github.sirruf.ember.qr.QrAction.Wifi)
        val m = io.github.sirruf.ember.qr.QrAction.of(link("Семья", "Hike")) as io.github.sirruf.ember.qr.QrAction.MeshChannels
        assertEquals(listOf("Семья", "Hike"), m.channels.map { it.name })
        assertTrue(io.github.sirruf.ember.qr.QrAction.of("https://example.org/x") is io.github.sirruf.ember.qr.QrAction.Link)
        assertTrue(io.github.sirruf.ember.qr.QrAction.of("просто текст") is io.github.sirruf.ember.qr.QrAction.Text)
    }

    @Test fun setChannelIsAdminToSelf() {
        val b = io.github.sirruf.ember.mesh.MeshCodec.setChannel(0x1234, 2, byteArrayOf(9), 77)
        assertTrue(b.isNotEmpty())
    }
}

class NetrunnerOrderTest {
    private fun s(id: String, rssi: Int, k: io.github.sirruf.ember.netrunner.SignalKind = io.github.sirruf.ember.netrunner.SignalKind.Ble) =
        io.github.sirruf.ember.netrunner.Signal(id, k, id, rssi, 0, "", rssi.toFloat())

    @Test fun rowsKeepTheirPlaces() {
        val now = listOf(s("c", -30), s("a", -40), s("t", -90, io.github.sirruf.ember.netrunner.SignalKind.Tag), s("n", -50))
        val shown = listOf("a", "b", "c")
        val kept = io.github.sirruf.ember.netrunner.Netrunner.arrange(shown, now, resort = false).map { it.id }
        assertEquals(listOf("t", "a", "c", "n"), kept) // b gone, the tag on top, n at the end, a/c not swapped
        assertEquals(listOf("c", "a", "t", "n"), io.github.sirruf.ember.netrunner.Netrunner.arrange(shown, now, resort = true).map { it.id })
    }
}

class RecordingsTest {
    private fun pcm(vararg loud: Boolean, seg: Int = 1600): ByteArray {
        val b = ByteArray(loud.size * seg * 2)
        loud.forEachIndexed { k, l -> for (i in 0 until seg) { val v = if (l) (if (i % 2 == 0) 8000 else -8000) else 0; val j = (k * seg + i) * 2; b[j] = v.toByte(); b[j + 1] = (v shr 8).toByte() } }
        return b
    }

    @Test fun cutsInTheQuietest() {
        // 100 ms blocks: loud, loud, loud, quiet×4, loud, loud → the cut falls inside the quiet stretch (0.3–0.7 s).
        val cut = io.github.sirruf.ember.recorder.Recordings.quietest(pcm(true, true, true, false, false, false, false, true, true))
        assertTrue("$cut", cut in 4800..11200)
        assertTrue(io.github.sirruf.ember.recorder.Recordings.rms(pcm(false, false)) < 0.001)
        assertTrue(io.github.sirruf.ember.recorder.Recordings.rms(pcm(true)) > 0.1)
    }

    @Test fun noteHasTitleSummaryAndTodos() {
        val r = io.github.sirruf.ember.recorder.Recording(1, 125_000, io.github.sirruf.ember.recorder.RecStatus.Done, title = "Планёрка", summary = "Релиз в пятницу.", todo = listOf("Собрать сборку"))
        val n = io.github.sirruf.ember.recorder.Recordings.note(r)
        assertTrue(n, n.startsWith("◉ Планёрка · ") && "Релиз в пятницу." in n && "• Собрать сборку" in n)
    }
}

class FocusTest {
    private val F = io.github.sirruf.ember.focus.Focus
    @Test fun roundsAndBreaks() {
        var s = F.start(io.github.sirruf.ember.focus.FocusState(workMin = 25), 0)
        assertEquals(25 * 60_000L, s.endsAt); assertTrue(s.quiet)
        s = F.pause(s, 60_000); assertEquals(24 * 60_000L, s.remaining(999_999)); assertFalse(s.quiet)
        s = F.resume(s, 100_000); assertEquals(100_000 + 24 * 60_000L, s.endsAt)
        s = F.next(s, 0); assertEquals(io.github.sirruf.ember.focus.FocusPhase.Break, s.phase); assertEquals(5 * 60_000L, s.length)
        s = F.next(s, 0); assertEquals(io.github.sirruf.ember.focus.FocusPhase.Idle, s.phase); assertEquals(2, s.round)
        val last = F.next(s.copy(round = 4, phase = io.github.sirruf.ember.focus.FocusPhase.Work), 0)
        assertEquals(15 * 60_000L, last.length)
        assertEquals(1, F.next(last, 0).round)
        assertEquals(30, F.minutes(io.github.sirruf.ember.focus.FocusState(workMin = 25), 1).workMin)
        assertEquals(5, F.minutes(io.github.sirruf.ember.focus.FocusState(workMin = 5), -3).workMin)
        // the break follows the work: a fifth of it, three times that after the last round, 30 at most
        val f = io.github.sirruf.ember.focus.FocusState()
        assertEquals(listOf(1, 3, 5, 10, 18), listOf(5, 15, 25, 50, 90).map { f.copy(workMin = it).rest })
        assertEquals(listOf(3, 9, 15, 30, 30), listOf(5, 15, 25, 50, 90).map { f.copy(workMin = it, round = 4).rest })
        // from a length that is not on the wheel's list
        assertEquals(40, F.minutes(io.github.sirruf.ember.focus.FocusState(workMin = 35), 1).workMin); assertEquals(30, F.minutes(io.github.sirruf.ember.focus.FocusState(workMin = 35), -1).workMin)
        assertEquals(90, F.minutes(io.github.sirruf.ember.focus.FocusState(workMin = 90), 1).workMin)
        // the ring under the finger: 30° is five minutes, over the top it goes on, and it stops at the ends
        assertEquals(listOf(25, 30, 20, 85, 90, 5), listOf(10f, 30f, -30f, 360f, 900f, -900f).map { F.dial(25, it) })
        assertEquals(20f, F.turn(170f, -170f), .01f); assertEquals(-20f, F.turn(-170f, 170f), .01f)
    }
}

class NightTest {
    private val N = io.github.sirruf.ember.ui.Night
    @Test fun onlyAtNightOnTheChargerAtHomeWhenIdle() {
        assertTrue(N.due(true, true, 23, true, 31_000))
        assertTrue(N.due(true, true, 3, true, 31_000))
        assertFalse(N.due(true, true, 7, true, 31_000))
        assertFalse(N.due(true, true, 21, true, 31_000))
        assertFalse(N.due(true, false, 23, true, 31_000))
        assertFalse(N.due(true, true, 23, false, 31_000))
        assertFalse(N.due(true, true, 23, true, 5_000))
        assertFalse(N.due(false, true, 23, true, 31_000))
    }
}
