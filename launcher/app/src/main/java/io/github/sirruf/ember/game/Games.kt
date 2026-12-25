package io.github.sirruf.ember.game

import android.content.Context
import io.github.sirruf.ember.app.Cue
import io.github.sirruf.ember.audio.Sfx
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The games on this R1. Left, a game waits as it was: the snake on pause (until the launcher restarts), the field of
 * 2048 is kept in the settings with both records.
 */
object Games {
    private val _snake = MutableStateFlow(Snake.fresh())
    val snake: StateFlow<SnakeState> = _snake
    private val _tiles = MutableStateFlow(Tiles.fresh())
    val tiles: StateFlow<TilesState> = _tiles
    private val _snakeBest = MutableStateFlow(0)
    val snakeBest: StateFlow<Int> = _snakeBest
    private val _tilesBest = MutableStateFlow(0)
    val tilesBest: StateFlow<Int> = _tilesBest

    private fun prefs(c: Context) = c.getSharedPreferences("games", Context.MODE_PRIVATE)

    fun load(c: Context) {
        val p = prefs(c)
        _snakeBest.value = p.getInt("snake_best", 0)
        _tilesBest.value = p.getInt("tiles_best", 0)
        Tiles.parse(p.getString("tiles", null))?.let { _tiles.value = it }
    }

    fun snake(change: (SnakeState) -> SnakeState) { _snake.value = change(_snake.value) }

    fun pause() = snake(Snake::pause)

    fun step(c: Context) {
        val was = _snake.value
        val s = Snake.step(was)
        _snake.value = s
        if (s.phase == SnakePhase.Over) {
            val record = s.score > _snakeBest.value
            if (record) { _snakeBest.value = s.score; prefs(c).edit().putInt("snake_best", s.score).apply() }
            Sfx.play(if (record) Cue.Notify else Cue.Error)
        } else if (s.score > was.score) Sfx.play(Cue.Flash)
    }

    /** The slides of the move for the screen, or null when nothing moved. */
    fun move(c: Context, d: Dir): List<Slide>? {
        val was = _tiles.value
        val (s, slides) = Tiles.move(was, d) ?: return null
        put(c, s)
        if (s.over) Sfx.play(Cue.Error) else if (s.top > was.top && s.top >= 128) Sfx.play(Cue.Notify)
        return slides
    }

    fun newTiles(c: Context) = put(c, Tiles.fresh())

    private fun put(c: Context, s: TilesState) {
        _tiles.value = s
        if (s.score > _tilesBest.value) _tilesBest.value = s.score
        prefs(c).edit().putString("tiles", Tiles.save(s)).putInt("tiles_best", _tilesBest.value).apply()
    }
}
