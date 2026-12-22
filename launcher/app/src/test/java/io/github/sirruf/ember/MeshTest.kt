package io.github.sirruf.ember

import io.github.sirruf.ember.accessory.AccKind
import io.github.sirruf.ember.app.DeckId
import io.github.sirruf.ember.app.Effect
import io.github.sirruf.ember.app.ListenPhase
import io.github.sirruf.ember.app.MeshView
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.input.R1Event
import io.github.sirruf.ember.mesh.FromRadio
import io.github.sirruf.ember.mesh.MeshCodec
import io.github.sirruf.ember.mesh.MeshNode
import io.github.sirruf.ember.mesh.ProtoReader
import io.github.sirruf.ember.mesh.ProtoWriter
import io.github.sirruf.ember.ui.distBearing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshTest {
    // ---- codec ----

    @Test fun varintsAndFixedRoundTrip() {
        val b = ProtoWriter().varint(1, 300).fixed32(2, 0xFFFFFFFFL).string(3, "Ворон").toByteArray()
        val r = ProtoReader(b)
        var a = 0L; var f = 0L; var s = ""
        r.each { n, _ -> when (n) { 1 -> { a = varint(); true }; 2 -> { f = fixed32(); true }; 3 -> { s = string(); true }; else -> false } }
        assertEquals(300L, a); assertEquals(0xFFFFFFFFL, f); assertEquals("Ворон", s)
    }

    @Test fun textPacketFromTheAir() {
        val data = ProtoWriter().varint(1, MeshCodec.PORT_TEXT.toLong()).bytes(2, "привет".toByteArray())
        val pkt = ProtoWriter().fixed32(1, 0xa1b2c3d4).fixed32(2, MeshCodec.BROADCAST).varint(3, 1).message(4, data)
            .fixed32(6, 77).varint(9, 1).varint(15, 3)
        val f = MeshCodec.fromRadio(ProtoWriter().message(2, pkt).toByteArray()) as FromRadio.Packet
        assertEquals(0xa1b2c3d4, f.p.from); assertEquals(1, f.p.channel); assertEquals("привет", String(f.p.payload)); assertEquals(2, f.p.hops)
    }

    @Test fun ourPacketGoesAsToRadioField1() {
        val b = MeshCodec.packet(MeshCodec.BROADCAST, 0, 5, MeshCodec.PORT_TEXT, "hi".toByteArray(), wantAck = true)
        val (n, w) = ProtoReader(b).tag()
        assertEquals(1, n); assertEquals(2, w)
    }

    @Test fun nodeInfoWithUserPositionAndBattery() {
        val user = ProtoWriter().string(1, "!0000beef").string(2, "Ворон").string(3, "VRN1")
        val pos = ProtoWriter().fixed32(1, (-33.8688 * 1e7).toLong().toInt().toLong() and 0xFFFFFFFFL).fixed32(2, (151.2093 * 1e7).toLong() and 0xFFFFFFFFL)
        val metrics = ProtoWriter().varint(1, 87)
        val info = ProtoWriter().varint(1, 0xbeef).message(2, user).message(3, pos).message(6, metrics).varint(9, 2)
        val n = (MeshCodec.fromRadio(ProtoWriter().message(4, info).toByteArray()) as FromRadio.Node).node
        assertEquals("VRN1", n.label); assertEquals("Ворон", n.name); assertEquals(87, n.battery); assertEquals(2, n.hops)
        assertEquals(-33.8688, n.lat!!, 1e-6); assertEquals(151.2093, n.lon!!, 1e-6)
    }

    @Test fun ourPositionKeepsTheSign() {
        val n = MeshCodec.withPosition(MeshNode(1), MeshCodec.position(-12.5, -70.25, 120, 1))
        assertEquals(-12.5, n.lat!!, 1e-6); assertEquals(-70.25, n.lon!!, 1e-6); assertEquals(120, n.alt)
    }

    @Test fun channelsAndConfigComplete() {
        val ch = ProtoWriter().varint(1, 1).message(2, ProtoWriter().string(3, "Поход")).varint(3, 2)
        val c = MeshCodec.fromRadio(ProtoWriter().message(10, ch).toByteArray()) as FromRadio.Channel
        assertEquals(1, c.index); assertEquals("Поход", c.channel!!.name)
        val off = MeshCodec.fromRadio(ProtoWriter().message(10, ProtoWriter().varint(1, 3)).toByteArray()) as FromRadio.Channel
        assertEquals(null, off.channel)
        assertEquals(FromRadio.ConfigComplete(42), MeshCodec.fromRadio(ProtoWriter().varint(7, 42).toByteArray()))
        val lora = ProtoWriter().message(6, ProtoWriter().varint(1, 1).varint(2, 4))
        assertEquals(FromRadio.Preset("MediumFast"), MeshCodec.fromRadio(ProtoWriter().message(5, lora).toByteArray()))
    }

    @Test fun distanceAndBearing() {
        val (d, b) = distBearing(55.0, 37.0, 55.009, 37.0) // ~1 km north
        assertEquals(1000.0, d, 15.0); assertEquals(0, b)
        assertEquals(90, distBearing(0.0, 0.0, 0.0, 0.01).second)
    }

    // ---- navigation ----

    private fun hw(s: UiState, e: R1Event) = reduce(s, UiEvent.Hw(e))
    private val inMesh = reduce(UiState(), UiEvent.Deck(DeckId.of(false, setOf(AccKind.Mesh)))).first.let { it.copy(deckGroup = DeckId.Air).let { g -> g.copy(deckIndex = g.home.indexOf(DeckId.Mesh)) } }
        .let { hw(it, R1Event.Press).first }

    @Test fun dictateConfirmSend() {
        val chat = reduce(inMesh, UiEvent.MeshOpen(MeshView.Chat("c:0"))).first
        val (rec, fx) = hw(chat, R1Event.LongStart)
        assertTrue(rec.listen is ListenPhase.Recording); assertEquals(listOf(Effect.StartListening), fx)
        assertEquals(Screen.Device(AccKind.Mesh), rec.screen) // stays in MESH, not the assistant
        val conf = reduce(rec, UiEvent.SpeechFinal("иду к вам")).first
        assertTrue(conf.listen is ListenPhase.Confirm)
        val (sent, fx2) = hw(conf, R1Event.Press)
        assertEquals(null, sent.listen); assertEquals(listOf(Effect.MeshSend("c:0", "иду к вам")), fx2)
    }

    @Test fun wheelDropsTheDraft() {
        val conf = reduce(reduce(inMesh, UiEvent.MeshOpen(MeshView.Chat("c:0"))).first.let { hw(it, R1Event.LongStart).first }, UiEvent.SpeechFinal("x")).first
        val (s, fx) = hw(conf, R1Event.WheelDown)
        assertEquals(null, s.listen); assertTrue(fx.isEmpty())
    }

    @Test fun backWalksChatThenListThenHome() {
        val chat = reduce(inMesh, UiEvent.MeshOpen(MeshView.Chat("d:7"))).first
        val list = reduce(chat, UiEvent.SwipeBack).first
        assertEquals(MeshView.Home, list.mesh); assertEquals(Screen.Device(AccKind.Mesh), list.screen)
        assertEquals(Screen.Clock, reduce(list, UiEvent.SwipeBack).first.screen)
    }
}
