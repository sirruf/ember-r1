package io.github.sirruf.ember

import io.github.sirruf.ember.app.DeckId
import io.github.sirruf.ember.app.GameKind
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.gameCovered
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.app.swipesBack
import io.github.sirruf.ember.game.Cell
import io.github.sirruf.ember.game.Dir
import io.github.sirruf.ember.game.Slide
import io.github.sirruf.ember.game.Snake
import io.github.sirruf.ember.game.SnakePhase
import io.github.sirruf.ember.game.SnakeState
import io.github.sirruf.ember.game.Tiles
import io.github.sirruf.ember.game.TilesState
import io.github.sirruf.ember.input.R1Event
import io.github.sirruf.ember.input.SideButtonDetector
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameTest {
    private val rng get() = Random(7)
    private val run = SnakeState(listOf(Cell(5, 5), Cell(4, 5), Cell(3, 5)), Dir.Right, food = Cell(0, 0), phase = SnakePhase.Running)

    @Test fun `snake - the wheel turns it from its own point of view, quick turns wait their step`() {
        assertEquals(Cell(5, 6), Snake.step(Snake.turn(run, clockwise = true)).body[0])
        assertEquals(Cell(5, 4), Snake.step(Snake.turn(run, clockwise = false)).body[0])
        // two clicks at once: a U-turn over two steps, not into itself
        val u = Snake.step(Snake.step(Snake.turn(Snake.turn(run, true), true)))
        assertEquals(SnakePhase.Running, u.phase); assertEquals(Dir.Left, u.dir); assertEquals(Cell(4, 6), u.body[0])
        assertEquals(3, (1..9).fold(run) { s, _ -> Snake.turn(s, true) }.turns.size)
    }

    @Test fun `snake - a swipe back is not a turn, and a swipe starts the game`() {
        assertEquals(emptyList<Dir>(), Snake.face(run, Dir.Left).turns)
        val ready = Snake.face(run.copy(phase = SnakePhase.Ready), Dir.Up)
        assertEquals(SnakePhase.Running, ready.phase); assertEquals(listOf(Dir.Up), ready.turns)
    }

    @Test fun `snake - eats and grows, goes through the edge, dies only on itself`() {
        val fed = Snake.step(run.copy(food = Cell(6, 5)), rng)
        assertEquals(4, fed.body.size); assertEquals(1, fed.score); assertFalse(fed.food in fed.body)
        val edge = run.copy(body = listOf(Cell(Snake.W - 1, 5), Cell(Snake.W - 2, 5)))
        assertEquals(Cell(0, 5), Snake.step(edge).body[0])
        // a 2 × 2 ring: the tail's cell is free in the same step
        val ring = run.copy(body = listOf(Cell(1, 1), Cell(1, 2), Cell(2, 2), Cell(2, 1)))
        assertEquals(SnakePhase.Running, Snake.step(ring).phase)
        assertEquals(SnakePhase.Over, Snake.step(ring.copy(body = ring.body + Cell(3, 1))).phase)
    }

    @Test fun `snake - paused it stands, over the press begins anew`() {
        val p = Snake.press(run)
        assertEquals(p, Snake.step(p)); assertEquals(run, Snake.press(p))
        val again = Snake.press(run.copy(phase = SnakePhase.Over, score = 9), rng)
        assertEquals(0, again.score); assertEquals(SnakePhase.Running, again.phase)
        assertTrue(Snake.stepMs(0) > Snake.stepMs(10)); assertEquals(110L, Snake.stepMs(500))
    }

    private fun field(vararg rows: String) = TilesState(rows.flatMap { it.split(" ").map(String::toInt) })

    @Test fun `2048 - a tile merges once a move, from the wall`() {
        val s = field("2 2 2 2", "2 2 4 0", "0 2 0 2", "4 2 2 0")
        val (l, slides) = Tiles.slide(s, Dir.Left)
        assertEquals(field("4 4 0 0", "4 4 0 0", "4 0 0 0", "4 4 0 0").cells, l.cells)
        assertEquals(4 + 4 + 4 + 4 + 4, l.score)
        assertTrue(Slide(3, 1, 2) in slides); assertEquals(s.cells.count { it > 0 }, slides.size)
        assertEquals(field("0 0 4 4", "0 0 4 4", "0 0 0 4", "0 0 4 4").cells, Tiles.slide(s, Dir.Right).first.cells)
        val col = field("2 0 0 0", "2 0 0 0", "4 0 0 0", "0 0 0 0")
        assertEquals(listOf(4, 4), Tiles.slide(col, Dir.Up).first.cells.let { listOf(it[0], it[4]) })
        assertEquals(listOf(4, 4), Tiles.slide(col, Dir.Down).first.cells.let { listOf(it[8], it[12]) })
    }

    @Test fun `2048 - a new tile only after a real move, over when nothing goes`() {
        val s = field("2 0 0 0", "4 0 0 0", "2 0 0 0", "4 0 0 0")
        assertNull(Tiles.move(s, Dir.Left)); assertFalse(s.over)
        assertEquals(5, Tiles.move(s, Dir.Right, rng)!!.first.cells.count { it > 0 })
        assertTrue(field("2 4 2 4", "4 2 4 2", "2 4 2 4", "4 2 4 2").over)
        assertFalse(field("2 4 2 4", "4 2 4 2", "2 4 2 4", "4 2 4 4").over)
        assertEquals(2, Tiles.fresh(rng).cells.count { it > 0 })
    }

    @Test fun `2048 - the field comes back as it was saved, a broken one does not`() {
        val s = field("2 0 0 0", "4 0 0 1024", "2 0 0 0", "4 0 0 0").copy(score = 77)
        assertEquals(s, Tiles.parse(Tiles.save(s)))
        for (bad in listOf(null, "", "1,2", "3" + ",0".repeat(16), "0" + ",0".repeat(16), "x" + ",0".repeat(16))) assertNull(Tiles.parse(bad))
    }

    @Test fun `the games are a group of the home, the wheel and the press go to the game`() {
        val open = reduce(UiState(), UiEvent.TapDeck(DeckId.Games)).first
        assertEquals(listOf(DeckId.Snake, DeckId.Tiles), open.home)
        val g = reduce(open, UiEvent.TapDeck(DeckId.Tiles)).first
        assertEquals(Screen.Game(GameKind.Tiles), g.screen)
        fun hw(e: R1Event) = reduce(g, UiEvent.Hw(e)).first
        assertEquals(g.pagePress + 1, hw(R1Event.Press).pagePress); assertEquals(g.pageNudge + 1, hw(R1Event.WheelUp).pageNudge)
        assertEquals(g.screen, hw(R1Event.Double).screen) // no camera
        assertTrue(hw(R1Event.LongStart).voice); assertTrue(gameCovered(hw(R1Event.LongStart)))
        // a sideways swipe is a move, not the way out; it still closes what is over the game
        assertFalse(swipesBack(g)); assertTrue(swipesBack(g.copy(shade = true))); assertTrue(swipesBack(open))
        val back = reduce(g, UiEvent.SwipeBack).first
        assertEquals(Screen.Clock, back.screen); assertEquals(DeckId.Games, back.deckGroup)
    }

    @Test fun `in a game the press is at once, three quick ones are still the SOS`() {
        val d = SideButtonDetector(longMs = 400, doubleMs = 280).apply { quick = true; triple = true }
        fun tap(at: Long): List<R1Event> { d.onDown(at); return d.onUp(at + 80) }
        assertEquals(listOf(R1Event.Press), tap(0)); assertNull(d.nextDeadline())
        assertEquals(listOf(R1Event.Press), tap(200)); assertEquals(listOf(R1Event.Triple), tap(400))
        assertEquals(listOf(R1Event.Press), tap(600)) // counted anew
        assertEquals(listOf(R1Event.Press), tap(1500)); assertEquals(listOf(R1Event.Press), tap(2500)); assertEquals(listOf(R1Event.Press), tap(3500))
        // a hold is still the voice
        d.onDown(5000); assertEquals(listOf(R1Event.LongStart), d.tick(5400)); assertEquals(listOf(R1Event.LongEnd), d.onUp(6000))
        d.triple = false
        assertEquals(List(3) { listOf(R1Event.Press) }, listOf(tap(7000), tap(7200), tap(7400)))
    }
}
