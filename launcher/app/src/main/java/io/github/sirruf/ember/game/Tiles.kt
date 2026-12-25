package io.github.sirruf.ember.game

import kotlin.random.Random

/** The 4 × 4 field of 2048 by rows; 0 — an empty cell. */
data class TilesState(val cells: List<Int>, val score: Int = 0) {
    val top: Int get() = cells.max()
    val over: Boolean get() = Dir.entries.none { Tiles.slide(this, it).first.cells != cells }
}

/** A tile of [value] went from one cell to another (or stayed): what the screen animates. */
data class Slide(val from: Int, val to: Int, val value: Int)

/** The rules of 2048, without Android. */
object Tiles {
    const val N = 4

    fun fresh(rng: Random = Random): TilesState = spawn(spawn(TilesState(List(N * N) { 0 }), rng), rng)

    /** The tiles moved and merged, before a new one comes. A tile merges once a move, the ones by the wall first. */
    fun slide(s: TilesState, d: Dir): Pair<TilesState, List<Slide>> {
        val out = MutableList(N * N) { 0 }
        val slides = mutableListOf<Slide>()
        var gained = 0
        for (line in 0 until N) {
            // The cells of this line, from the wall the tiles go to.
            val at = (0 until N).map { i ->
                when (d) {
                    Dir.Left -> line * N + i
                    Dir.Right -> line * N + N - 1 - i
                    Dir.Up -> i * N + line
                    Dir.Down -> (N - 1 - i) * N + line
                }
            }
            var put = -1
            var open = false // the last tile put may still merge
            for (i in at) {
                val v = s.cells[i]
                if (v == 0) continue
                if (open && out[at[put]] == v) { out[at[put]] = v * 2; gained += v * 2; open = false }
                else { put++; out[at[put]] = v; open = true }
                slides += Slide(i, at[put], v)
            }
        }
        return TilesState(out, s.score + gained) to slides
    }

    /** A move with the new tile, or null when nothing can go that way (then nothing comes either). */
    fun move(s: TilesState, d: Dir, rng: Random = Random): Pair<TilesState, List<Slide>>? {
        val (n, slides) = slide(s, d)
        return if (n.cells == s.cells) null else spawn(n, rng) to slides
    }

    private fun spawn(s: TilesState, rng: Random): TilesState {
        val at = s.cells.indices.filter { s.cells[it] == 0 }.randomOrNull(rng) ?: return s
        return s.copy(cells = s.cells.toMutableList().also { it[at] = if (rng.nextInt(10) == 0) 4 else 2 })
    }

    fun save(s: TilesState): String = (s.cells + s.score).joinToString(",")

    /** A saved field, or null when it is not one. */
    fun parse(t: String?): TilesState? {
        val n = t?.split(",")?.map { it.toIntOrNull() ?: return null } ?: return null
        if (n.size != N * N + 1 || n.any { it < 0 } || n.dropLast(1).any { it != 0 && (it < 2 || it and (it - 1) != 0) } || n.dropLast(1).all { it == 0 }) return null
        return TilesState(n.dropLast(1), n.last())
    }
}
