package io.github.sirruf.ember

import io.github.sirruf.ember.accessory.AccKind
import io.github.sirruf.ember.accessory.FlipperCodec
import io.github.sirruf.ember.accessory.FlipperCodec.Key
import io.github.sirruf.ember.app.Effect
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.input.R1Event
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlipperCodecTest {
    @Test fun `a ping is a framed Main with id and the ping body`() {
        val b = FlipperCodec.request(1, FlipperCodec.PING_REQ, FlipperCodec.W().bytes(1, byteArrayOf(7)).done())
        // len 7: [08 01] id=1, [2a 03] field 5 len 3, [0a 01 07] data
        assertArrayEquals(byteArrayOf(7, 0x08, 0x01, 0x2a, 0x03, 0x0a, 0x01, 0x07), b)
    }

    @Test fun `answers split across notifications come out whole, several in one chunk too`() {
        val a = FlipperCodec.request(3, FlipperCodec.DEVICE_INFO_RESP, FlipperCodec.W().str(1, "hardware_name").str(2, "Audrush4").done(), hasNext = true)
        val b = FlipperCodec.request(3, FlipperCodec.DEVICE_INFO_RESP, FlipperCodec.W().str(1, "firmware_version").str(2, "1.3.4").done())
        val all = a + b
        val f = FlipperCodec.Framer()
        val got = f.feed(all.copyOfRange(0, 5)) + f.feed(all.copyOfRange(5, all.size))
        assertEquals(2, got.size)
        val m = FlipperCodec.parse(got[0])
        assertEquals(3, m.id); assertTrue(m.hasNext); assertEquals(FlipperCodec.DEVICE_INFO_RESP, m.field)
        assertEquals("Audrush4", FlipperCodec.str(m.body, 2))
        assertFalse(FlipperCodec.parse(got[1]).hasNext)
    }

    @Test fun `screen pixels - pages of 8 rows, low bit on top`() {
        val frame = ByteArray(1024)
        frame[1 * 128 + 5] = 0b100 // x 5, y 8+2
        assertTrue(FlipperCodec.pixel(frame, 5, 10))
        assertFalse(FlipperCodec.pixel(frame, 5, 9))
    }

    @Test fun `big values use more varint bytes`() {
        assertArrayEquals(byteArrayOf(0x08, 0xAC.toByte(), 0x02), FlipperCodec.W().uint(1, 300).done())
    }
}

class FlipperRemoteTest {
    private val remote = UiState(screen = Screen.Device(AccKind.Flipper), pageEdit = true)
    private fun UiState.hw(e: R1Event) = reduce(this, UiEvent.Hw(e))

    @Test fun `wheel and button drive the Flipper, a hold turns the wheel sideways, back leaves the remote`() {
        assertEquals(listOf(Effect.Flipper(Key.UP)), remote.hw(R1Event.WheelUp).second)
        assertEquals(listOf(Effect.Flipper(Key.OK)), remote.hw(R1Event.Press).second)
        assertEquals(listOf(Effect.Flipper(Key.BACK)), remote.hw(R1Event.Double).second)
        val side = remote.hw(R1Event.LongStart).first
        assertEquals(listOf(Effect.Flipper(Key.RIGHT)), side.hw(R1Event.WheelDown).second)
        val out = side.hw(R1Event.Back).first
        assertFalse(out.pageEdit); assertFalse(out.flipAxis); assertEquals(Screen.Device(AccKind.Flipper), out.screen)
    }
}

class AirTest {
    private val air = io.github.sirruf.ember.accessory.Air

    @Test fun `a decoded signal - first line is the title, a repeat counts and moves up`() {
        val a = air.signal("Princeton 24bit\nKey:0x00ABCD\nTE:350us", 433_920_000, -60, 1)
        assertEquals("Princeton 24bit", a.title); assertEquals("Key:0x00ABCD · TE:350us", a.detail)
        val b = air.signal("CAME 12bit\nKey:0x123", 433_920_000, -70, 2)
        val list = air.add(air.add(air.add(emptyList(), a), b), a.copy(seen = 3))
        assertEquals(listOf("Princeton 24bit", "CAME 12bit"), list.map { it.title })
        assertEquals(2, list[0].count)
    }

    @Test fun `frequencies step around the list, an unknown one starts at 433_92`() {
        assertEquals(434_420_000L, air.step(433_920_000, 1))
        assertEquals(300_000_000L, air.step(915_000_000, 1))
        assertEquals(434_420_000L, air.step(1, 1))
        assertEquals("433.92", air.mhz(433_920_000))
    }

    @Test fun `a file write part carries the path and the data inside File`() {
        val b = FlipperCodec.writePart("/a", byteArrayOf(9))
        val f = FlipperCodec.fields(b)
        assertEquals("/a", (f[1]!![0] as ByteArray).toString(Charsets.UTF_8))
        assertArrayEquals(byteArrayOf(9), FlipperCodec.fields(f[2]!![0] as ByteArray)[4]!![0] as ByteArray)
    }

    @Test fun `netrunner - the air view is a menu, back returns to the list`() {
        val s = UiState(screen = Screen.Netrunner, pageEdit = true, pageRows = 5)
        assertEquals(1, reduce(s, UiEvent.Hw(R1Event.WheelDown)).first.pageIndex)
        assertEquals(1, reduce(s, UiEvent.Hw(R1Event.Press)).first.pagePress)
        val back = reduce(s, UiEvent.Hw(R1Event.Back)).first
        assertEquals(Screen.Netrunner, back.screen); assertFalse(back.pageEdit)
    }
}

class CardsTest {
    private val C = io.github.sirruf.ember.accessory.Cards

    @Test fun `a card line - kind, number, details, the same card again moves up`() {
        val a = C.read("c\tnfc\tMifare Classic 1K\t04A1B2C3\tATQA 0004 · SAK 08 · ISO14443-3A".split('\t'), 1)!!
        assertEquals("Mifare Classic 1K", a.type); assertEquals("04A1B2C3", a.id); assertEquals("04:A1:B2:C3", C.pretty(a.id))
        val b = C.read("c\trfid\tEM4100\t0A00112233\tEM-Micro · FC: 0 Card: 4386".split('\t'), 2)!!
        val list = C.add(C.add(C.add(emptyList(), a), b), a.copy(at = 3))
        assertEquals(listOf("Mifare Classic 1K", "EM4100"), list.map { it.type })
        assertEquals(null, C.read(listOf("hello", "nfc"), 1))
    }

    @Test fun `flipper - cards open from its card, back returns`() {
        val s = UiState(screen = Screen.Device(AccKind.Flipper))
        val cards = reduce(s, UiEvent.FlipCards).first
        assertTrue(cards.flipCards)
        assertFalse(reduce(cards, UiEvent.Hw(R1Event.Back)).first.flipCards)
    }
}

class CardFilesTest {
    private val C = io.github.sirruf.ember.accessory.Cards

    @Test fun `a card file on the Flipper - its kind and number under the file name, a read knows it`() {
        val nfc = C.fromFile("/ext/nfc/Office.nfc", "Filetype: Flipper NFC device\nVersion: 4\nDevice type: Mifare Classic\nUID: 04 A1 B2 C3\nATQA: 00 04\nSAK: 08\nBlock 0: 04 A1 ...")!!
        assertEquals("Office", nfc.name); assertEquals("04A1B2C3", nfc.id)
        val rfid = C.fromFile("/ext/lfrfid/Gate.rfid", "Filetype: Flipper RFID key\nVersion: 1\nKey type: EM4100\nData: 0A 00 11 22 33\n")!!
        assertEquals("EM4100", rfid.type); assertEquals("0A00112233", rfid.id)
        val read = C.read("c\tnfc\tMifare Classic 1K\t04A1B2C3\tSAK 08".split('\t'), 1)!!
        assertEquals("Office", C.known(read, listOf(nfc, rfid))?.name)
        assertEquals(null, C.fromFile("/ext/nfc/x.nfc", "Device type: NTAG215\n"))
    }
}
