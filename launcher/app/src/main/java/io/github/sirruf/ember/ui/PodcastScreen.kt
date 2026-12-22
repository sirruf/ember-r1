package io.github.sirruf.ember.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.sirruf.ember.app.PodView
import io.github.sirruf.ember.podcast.Dl
import io.github.sirruf.ember.podcast.Downloads
import io.github.sirruf.ember.podcast.Episode
import io.github.sirruf.ember.podcast.PodState
import io.github.sirruf.ember.podcast.Show
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the podcast lists can ask of the app. */
class PodActions(val open: (Show) -> Unit, val sub: (Show) -> Unit, val deleteAll: () -> Unit)

/**
 * The lists inside «Плеер»: the subscriptions with what is downloaded, the genres, what the search found, and a show —
 * subscribe, then its episodes newest first with where each was left.
 */
@Composable
fun PodcastScreen(view: PodView, s: PodState, f: PlayerFind, dl: Map<String, Dl>, wheelIndex: Int, press: Int, flash: String?, onRows: (Int) -> Unit,
                  l: ListenActions, a: PodActions) = OsScale {
    val items: List<MenuItem> = when (view) {
        PodView.Home -> buildList {
            if (s.subs.isEmpty()) add(MenuItem.Note(t("player.subs.none")))
            s.subs.forEach { sh -> add(MenuItem.Action(sh.title, "›", sh.author.uppercase().ifBlank { null }, id = "show:" + sh.feed) { a.open(sh) }) }
            val saved = Downloads.episodes()
            if (saved.isNotEmpty()) {
                add(MenuItem.Section(t("podcast.downloaded")))
                saved.forEach { add(episodeRow(it, l.episode)) }
            }
            if (dl.values.any { it.done }) {
                add(MenuItem.Section(t("podcast.storage")))
                add(MenuItem.Action(t("podcast.delete_downloads"), Downloads.size(dl.values.filter { it.done }.sumOf { it.bytes }),
                    t("podcast.heard_ones_go_by"), id = "dl-all", confirm = t("pod.deleteAll")) { a.deleteAll() })
            }
        }
        PodView.Genres -> genreItems(l.find)
        PodView.Found -> foundItems(f, l, a.open)
        is PodView.Open -> buildList {
            val sh = view.show
            val on = s.subs.any { it.feed == sh.feed }
            add(MenuItem.Action(if (on) t("podcast.subscribed") else t("podcast.subscribe"),
                caption = if (on) t("podcast.press_unsubscribe") else sh.author.uppercase().ifBlank { null },
                id = "sub", confirm = if (on) t("pod.unsubscribe") else null) { a.sub(sh) })
            val eps = s.episodes[sh.feed].orEmpty()
            if (eps.isEmpty()) add(MenuItem.Note(if (s.loading) t("podcast.loading_episodes") else s.error ?: t("podcast.no_episodes")))
            eps.forEach { ep ->
                val d = date(ep.date) + " · " + leftText(s, ep) + if (dl[ep.id]?.done == true) " · ↓" else ""
                add(episodeRow(ep, l.episode).let { it.copy(value = if (it.value == "▶" && s.progress[ep.id]?.done == true) "✓" else it.value, caption = d) })
            }
        }
    }
    val (title, sub) = when (view) {
        PodView.Home -> t("player.podcasts") to "// ${s.subs.size}"
        PodView.Genres -> t("player.genres") to null
        PodView.Found -> t("player.results") to if (f.loading) null else "// ${f.stations.size + f.shows.size}"
        is PodView.Open -> view.show.title to "// ${s.episodes[view.show.feed]?.size ?: "…"}"
    }
    // A show opens on its newest episode, the results on the best one.
    val focus = when (view) {
        is PodView.Open -> s.episodes[view.show.feed]?.firstOrNull()?.let { "ep:" + it.id }
        PodView.Found -> f.stations.firstOrNull()?.let { "st:" + it.id } ?: f.shows.firstOrNull()?.let { "show:" + it.feed }
        else -> null
    }
    OsScreen(title, sub, t("player.hint"), flash) { OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f), focus) }
}

private fun date(sec: Long): String = if (sec <= 0) "—" else
    Instant.ofEpochSecond(sec).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM", I18n.lang.locale)).uppercase().trimEnd('.')

/** «60 МИН», «ОСТАЛОСЬ 20 МИН», «ПРОСЛУШАН». */
internal fun leftText(s: PodState, ep: Episode): String {
    val pr = s.progress[ep.id]
    val dur = (pr?.durMs?.takeIf { it > 0 } ?: (ep.durationS * 1000L))
    return when {
        pr?.done == true -> t("podcast.heard")
        pr != null && pr.posMs > 15_000 && dur > 0 -> t("podcast.min_left", "n" to maxOf(1, (dur - pr.posMs) / 60_000))
        dur > 0 -> t("podcast.min", "n" to maxOf(1, dur / 60_000))
        else -> "—"
    }
}
