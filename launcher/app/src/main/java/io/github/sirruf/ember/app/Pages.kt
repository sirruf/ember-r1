package io.github.sirruf.ember.app

import kotlin.math.abs

/**
 * The page a state is drawn on. Coarser than [routeKey]: a menu, a value under the wheel, a step of the camera or the
 * tour are the same page. Another key — the pages slide.
 */
fun pageKey(s: UiState): String = when (s.screen) {
    Screen.Alarms -> "alarms" // an alarm's menu is over the list
    Screen.Chat -> "chat"
    is Screen.Camera -> "camera"
    is Screen.Tour -> "tour"
    else -> routeKey(s).removeSuffix("/menu")
}

/** What «back» would show, or null when it would not leave the page (home, an open menu). Changes nothing. */
fun peekBack(s: UiState): UiState? {
    val covered = s.shade || s.sos || s.voice || s.player != SheetAt.Closed || s.toolAsk != null
    if (covered) return null
    return reduce(s, UiEvent.SwipeBack).first.copy(flash = null).takeIf { pageKey(it) != pageKey(s) }
}

/** From [old] to [new] is a way back (one step or several: a deleted note goes to the list past its menu): the old page leaves and uncovers the other. */
fun goesBack(old: UiState, new: UiState): Boolean {
    val to = pageKey(new)
    var s = old.copy(shade = false, voice = false, sos = false, player = SheetAt.Closed, toolAsk = null, flash = null)
    repeat(8) {
        val b = reduce(s, UiEvent.SwipeBack).first.copy(flash = null)
        if (pageKey(b) == to && pageKey(b) != pageKey(s)) return true
        s = b
    }
    return depth(new.screen) < depth(old.screen)
}

/** How deep a screen sits. */
fun depth(s: Screen): Int = when (s) {
    Screen.Clock -> 0
    Screen.Settings, Screen.Chat, Screen.Player, Screen.Alarms, Screen.Notes, Screen.Sms, Screen.Photos, Screen.Netrunner, Screen.Recorder, Screen.Focus, Screen.Map, is Screen.Device, is Screen.Game -> 2
    is Screen.Settings2, is Screen.Camera, is Screen.Portal, is Screen.WebLogin, Screen.Podcasts, Screen.Radio -> 3
    is Screen.Qr -> if (s.raw == null) 3 else 4
    is Screen.Call -> 4
    Screen.Welcome -> 1
    is Screen.Tour -> 4
}

/**
 * The finger let the page go [x] px aside (its sign — the side it was pulled to) at [v] px/s, of [width]: true — it
 * leaves. A flick decides by its direction; a slow one by where it stands, a third of the way.
 */
fun pageLeaves(x: Float, v: Float, width: Float, flick: Float): Boolean =
    if (x == 0f) false else if (abs(v) > flick) (v > 0) == (x > 0) else abs(x) > width / 3

/** The rows a page drawn under the finger already reported, for the reducer when it becomes the page itself. */
fun rowsOf(s: UiState): UiEvent.PageRows? =
    if (s.pageRoute != routeKey(s)) null
    else UiEvent.PageRows(s.pageRows, s.pageIds, s.pageRoute, s.pageDanger, if (s.pageIndex < 0) HEADER else s.pageIds.getOrNull(s.pageIndex))
