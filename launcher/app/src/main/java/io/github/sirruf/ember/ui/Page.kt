package io.github.sirruf.ember.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf

/**
 * What a page needs from the screen host: the [route] it is drawn for, the row asking «press again» ([confirm]),
 * whether the header «‹ Title» is selected ([header]), and [report] — the page's rows to the reducer.
 * Null outside a hosted page (previews, tests): the page falls back to the old press counter.
 */
class PageHost(
    val route: String,
    val confirm: String?,
    val header: Boolean,
    /** The id of the selected row (null on the header or before the rows are known). */
    val selected: String? = null,
    val report: (count: Int, ids: List<String>, danger: Set<String>, focus: String?) -> Unit,
    /** A finger on a row that asks a second press: the first tap asks, the second runs. */
    val tap: (id: String) -> Unit = {},
    /** A finger on the title: back (the same as the header row and the swipe). */
    val back: (() -> Unit)? = null,
)

val LocalPage = compositionLocalOf<PageHost?> { null }

/** This row of the hosted page asks «press again» now. */
@Composable
fun asking(id: String): Boolean = LocalPage.current?.confirm == id

/** The page is the one on screen, not one waiting under it ([PageStack]). */
val LocalLive = compositionLocalOf { true }

/** The header is selected: no row draws itself selected (the reducer's index −1 would clamp to the first row). */
val LocalHeaderFocus = compositionLocalOf { false }

/**
 * Actions of the rows on screen, by route and row id. A press is decided in the reducer ([io.github.sirruf.ember.app.Effect.RunRow]
 * names the route and the row it was on); the view model runs it here at once, on that row, or not at all when that
 * page is gone.
 */
object PageActions {
    private val pages = HashMap<String, Pair<Any, Map<String, () -> Unit>>>()

    fun set(route: String, owner: Any, actions: Map<String, () -> Unit>) { pages[route] = owner to actions }
    fun clear(route: String, owner: Any) { if (pages[route]?.first === owner) pages.remove(route) }

    /** True when the row was there and ran. */
    fun run(route: String, id: String): Boolean = pages[route]?.second?.get(id)?.let { it(); true } ?: false
}

/**
 * A page's rows, for any screen: reports them (ids, which ask a second press, where to start) and keeps their actions
 * for the press. [ids] in screen order; [actions] by id.
 */
@Composable
fun PageRows(ids: List<String>, actions: Map<String, () -> Unit>, danger: Set<String> = emptySet(), focus: String? = null) {
    val host = LocalPage.current ?: return
    LaunchedEffect(host.route, ids, danger) { host.report(ids.size, ids, danger, focus) }
    val owner = androidx.compose.runtime.remember { Any() }
    SideEffect { PageActions.set(host.route, owner, actions) }
    DisposableEffect(host.route) { onDispose { PageActions.clear(host.route, owner) } }
}
