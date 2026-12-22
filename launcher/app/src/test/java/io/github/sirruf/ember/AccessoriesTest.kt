package io.github.sirruf.ember

import io.github.sirruf.ember.accessory.AccKind
import io.github.sirruf.ember.accessory.Accessories
import io.github.sirruf.ember.app.DeckId
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.input.R1Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

class AccessoriesTest {
    private fun hw(s: UiState, e: R1Event) = reduce(s, UiEvent.Hw(e)).first

    @Test fun noAccessoriesNoRows() = assertEquals(DeckId.base, DeckId.of(portal = false))

    @Test fun pairedAccessoriesGoAtTheEndBeforeSettings() = assertEquals(
        listOf(DeckId.Portal) + DeckId.base.dropLast(1) + listOf(DeckId.Mesh, DeckId.Flipper, DeckId.System),
        DeckId.of(portal = true, setOf(AccKind.Flipper, AccKind.Mesh)))

    @Test fun meshRowOpensDeviceAndBackGoesHome() {
        val deck = DeckId.of(false, setOf(AccKind.Mesh))
        val s = reduce(UiState(), UiEvent.Deck(deck)).first.let { it.copy(deckGroup = DeckId.Air).let { g -> g.copy(deckIndex = g.home.indexOf(DeckId.Mesh)) } }
        val open = hw(s, R1Event.Press)
        assertEquals(Screen.Device(AccKind.Mesh), open.screen)
        assertEquals(Screen.Clock, reduce(open, UiEvent.SwipeBack).first.screen)
    }

    @Test fun forgettingKeepsTheSelectedRow() {
        val s = reduce(UiState(), UiEvent.Deck(DeckId.of(false, setOf(AccKind.Mesh)))).first.copy(deckIndex = 2) // Notes
        val after = reduce(s, UiEvent.Deck(DeckId.of(false))).first
        assertEquals(DeckId.Notes, after.home[after.deckIndex])
    }

    @Test fun classifiesByServiceOrName() {
        assertEquals(AccKind.Mesh, Accessories.kindOf(listOf(Accessories.MESH_SERVICE), "VRN0_1a2b"))
        assertEquals(AccKind.Mesh, Accessories.kindOf(emptyList(), "Meshtastic_1a2b"))
        assertEquals(AccKind.Flipper, Accessories.kindOf(listOf(UUID.fromString("00003082-0000-1000-8000-00805f9b34fb")), null))
        assertEquals(AccKind.Flipper, Accessories.kindOf(emptyList(), "Flipper Kot"))
        assertNull(Accessories.kindOf(emptyList(), "AirPods Pro"))
    }
}

class AccStateOffTest {
    @org.junit.Test fun switchedOffLeavesKinds() {
        val m = io.github.sirruf.ember.accessory.Accessory(io.github.sirruf.ember.accessory.AccKind.Mesh, "AA", "node")
        val f = io.github.sirruf.ember.accessory.Accessory(io.github.sirruf.ember.accessory.AccKind.Flipper, "BB", "flip")
        val s = io.github.sirruf.ember.accessory.AccState(paired = listOf(m, f), off = setOf("AA"))
        org.junit.Assert.assertEquals(setOf(io.github.sirruf.ember.accessory.AccKind.Flipper), s.kinds)
        org.junit.Assert.assertEquals(m, s.of(io.github.sirruf.ember.accessory.AccKind.Mesh))
        org.junit.Assert.assertFalse(s.enabled(m))
    }
}
