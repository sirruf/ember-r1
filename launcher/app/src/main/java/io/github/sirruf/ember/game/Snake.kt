package io.github.sirruf.ember.game

import kotlin.random.Random

/** Clockwise, so a turn is a step of the ordinal. */
enum class Dir(val dx: Int, val dy: Int) {
    Up(0, -1), Right(1, 0), Down(0, 1), Left(-1, 0);

    fun turn(clockwise: Boolean): Dir = entries[(ordinal + if (clockwise) 1 else 3) % 4]
    fun opposite(d: Dir): Boolean = (ordinal + 2) % 4 == d.ordinal
}

data class Cell(val x: Int, val y: Int)

enum class SnakePhase { Ready, Running, Paused, Over }

/** [body] — head first; [turns] — turns waiting, one per step; [food] null — the field is full (the game is won). */
data class SnakeState(
    val body: List<Cell>,
    val dir: Dir = Dir.Right,
    val turns: List<Dir> = emptyList(),
    val food: Cell?,
    val score: Int = 0,
    val phase: SnakePhase = SnakePhase.Ready,
)

/**
 * The snake's rules, without Android. The wheel steers from the snake's own point of view (down — clockwise), a swipe
 * says the side itself. The edges are open: it comes out on the other side; only its own body ends the game.
 */
object Snake {
    const val W = 15
    const val H = 17
    /** Turns made faster than the snake steps wait, but not more than this. */
    private const val QUEUE = 3

    fun fresh(rng: Random = Random): SnakeState {
        val body = List(4) { Cell(W / 2 - it, H / 2) }
        return SnakeState(body, food = food(body, rng))
    }

    /** One step's length: quicker with every bite, down to a floor. */
    fun stepMs(score: Int): Long = (240L - score * 4).coerceAtLeast(110L)

    /** The press: start, pause, go on; over — a new game at once. */
    fun press(s: SnakeState, rng: Random = Random): SnakeState = when (s.phase) {
        SnakePhase.Ready, SnakePhase.Paused -> s.copy(phase = SnakePhase.Running)
        SnakePhase.Running -> pause(s)
        SnakePhase.Over -> fresh(rng).copy(phase = SnakePhase.Running)
    }

    fun pause(s: SnakeState): SnakeState = if (s.phase == SnakePhase.Running) s.copy(phase = SnakePhase.Paused) else s

    fun turn(s: SnakeState, clockwise: Boolean): SnakeState =
        if (s.phase != SnakePhase.Running) s else queue(s, (s.turns.lastOrNull() ?: s.dir).turn(clockwise))

    /** A swipe; it also starts a waiting or a paused game. Straight back is not a turn. */
    fun face(s: SnakeState, d: Dir): SnakeState {
        if (s.phase == SnakePhase.Over) return s
        val last = s.turns.lastOrNull() ?: s.dir
        val on = s.copy(phase = SnakePhase.Running)
        return if (d == last || d.opposite(last)) on else queue(on, d)
    }

    private fun queue(s: SnakeState, d: Dir) = if (s.turns.size >= QUEUE) s else s.copy(turns = s.turns + d)

    fun step(s: SnakeState, rng: Random = Random): SnakeState {
        if (s.phase != SnakePhase.Running) return s
        val dir = s.turns.firstOrNull() ?: s.dir
        val head = Cell((s.body[0].x + dir.dx + W) % W, (s.body[0].y + dir.dy + H) % H)
        val eats = head == s.food
        // The tail moves away in the same step, so its cell is free, unless the snake grows.
        val rest = if (eats) s.body else s.body.dropLast(1)
        if (head in rest) return s.copy(phase = SnakePhase.Over, turns = emptyList())
        val body = listOf(head) + rest
        val food = if (eats) food(body, rng) else s.food
        return s.copy(body = body, dir = dir, turns = s.turns.drop(1), food = food, score = if (eats) s.score + 1 else s.score,
            phase = if (food == null) SnakePhase.Over else s.phase)
    }

    private fun food(body: List<Cell>, rng: Random): Cell? {
        val taken = body.toSet()
        return (0 until W * H).map { Cell(it % W, it / W) }.filter { it !in taken }.randomOrNull(rng)
    }
}
