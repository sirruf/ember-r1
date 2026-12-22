package io.github.sirruf.ember.app

import kotlin.math.abs

/** How far a bottom sheet is pulled out: not at all, its short form, the whole screen. */
enum class SheetAt { Closed, Mini, Full }

/** Up from here (seconds of travel at the release speed) decides where a let-go sheet lands. */
private const val THROW_S = 0.18f

/**
 * Where a sheet goes when the finger lets it go: [y] px of it are out, [v] is the speed (px/s, up is +), [mini] and
 * [full] are its heights. It lands on the stop nearest to where the throw would carry it; a flick ([flick] px/s and
 * faster) always leaves the stop it is at, however short the way was.
 */
fun sheetTarget(y: Float, v: Float, mini: Float, full: Float, flick: Float): SheetAt {
    val stops = listOf(SheetAt.Closed to 0f, SheetAt.Mini to mini, SheetAt.Full to full)
    val to = y + v * THROW_S
    val near = stops.minBy { abs(it.second - to) }
    return when {
        v > flick && near.second <= y -> stops.firstOrNull { it.second > y } ?: stops.last()
        v < -flick && near.second >= y -> stops.lastOrNull { it.second < y } ?: stops.first()
        else -> near
    }.first
}
