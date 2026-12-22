package io.github.sirruf.ember.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.sirruf.ember.podcast.Downloads
import io.github.sirruf.ember.podcast.Episode
import io.github.sirruf.ember.podcast.PodcastPlayer
import io.github.sirruf.ember.podcast.Podcasts
import io.github.sirruf.ember.podcast.Show
import io.github.sirruf.ember.radio.Genres
import io.github.sirruf.ember.radio.RadioPlayer
import io.github.sirruf.ember.radio.Station

/** One search over both catalogues: what was asked and what came. */
data class PlayerFind(
    val query: String = "", val loading: Boolean = false, val stations: List<Station> = emptyList(), val shows: List<Show> = emptyList(),
    /** Neither catalogue answered. */
    val failed: Boolean = false,
)

/** What the lists of «Плеер» can ask of the app: a press on something that plays starts it and takes the sheet out. */
class ListenActions(
    val now: () -> Unit, val find: (String) -> Unit, val station: (Station) -> Unit, val episode: (Episode) -> Unit,
    val stations: () -> Unit, val genres: () -> Unit, val podcasts: () -> Unit,
)

/** The keyboard for the search over stations and podcasts (hold there dictates). */
fun askWhatToPlay(find: (String) -> Unit) = Keys.open(KeySession(KeyField.Chat, t("player.find"), t("player.find.sub"), t("player.find.empty"),
    t("player.find_2"), maxLength = 60, onDone = { find(it); true }))

/** A station's row, the same in every list: ★ mine, the country and the genre, «играет» on the one that plays. */
@Composable
fun stationRow(s: Station, onPress: (Station) -> Unit): MenuItem.Action {
    val r by RadioPlayer.state.collectAsState()
    val mine = r.favorites.any { it.id == s.id }
    val meta = listOf(s.country, s.tags.substringBefore(',')).filter { it.isNotBlank() }.joinToString(" · ").uppercase()
    return MenuItem.Action((if (mine) "★ " else "") + s.name, if (r.playing && r.station?.id == s.id) t("player.on") else "▶", meta.ifEmpty { null }, id = "st:" + s.id) { onPress(s) }
}

/** An episode's row: the show, how much is left. */
@Composable
fun episodeRow(e: Episode, onPress: (Episode) -> Unit): MenuItem.Action {
    val p by PodcastPlayer.state.collectAsState()
    val s by Podcasts.state.collectAsState()
    return MenuItem.Action(e.title, if (p.playing && p.episode?.id == e.id) t("player.on") else "▶", leftText(s, e) + " · " + e.show.uppercase(), id = "ep:" + e.id) { onPress(e) }
}

/**
 * «Плеер»: what to put on, as on an iPod — a short list, the wheel picks, the press plays or goes deeper. What plays,
 * the search, the episodes left half-heard and the person's stations are right here; the catalogues are one press away.
 */
@Composable
fun PlayerScreen(wheelIndex: Int, press: Int, flash: String?, onRows: (Int) -> Unit, a: ListenActions) = OsScale {
    val now = nowPlaying()
    val r by RadioPlayer.state.collectAsState()
    val pods by Podcasts.state.collectAsState()
    val p by PodcastPlayer.state.collectAsState()
    val dl by Downloads.state.collectAsState()
    val left = remember(pods.progress.size, pods.known, pods.episodes, p.episode, now?.radio) {
        Podcasts.unfinished().filter { now?.radio != false || it.id != p.episode?.id }.take(3)
    }
    val items = buildList {
        if (now != null) add(MenuItem.Action(now.title, "›", (if (now.playing) "▶ " + t(if (now.radio) "sheet.air" else "sheet.playing") else "‖ " + t("sheet.paused")) + (now.sub?.let { " · $it" } ?: ""),
            id = "now", onPress = a.now))
        add(MenuItem.Action("⌕ " + t("player.find"), "›", t("player.find.cap"), id = "find") { askWhatToPlay(a.find) })
        if (left.isNotEmpty()) {
            add(MenuItem.Section(t("player.continue")))
            left.forEach { add(episodeRow(it, a.episode)) }
        }
        add(MenuItem.Section(t("player.mine")))
        if (r.favorites.isEmpty()) add(MenuItem.Note(t("player.mine.none")))
        r.favorites.forEach { s -> add(stationRow(s, a.station).let { it.copy(label = s.name, caption = null) }) }
        add(MenuItem.Section(t("player.more")))
        add(MenuItem.Action(t("player.popular"), "›", id = "popular", onPress = a.stations))
        add(MenuItem.Action(t("player.genres"), "›", id = "genres", onPress = a.genres))
        val saved = dl.values.count { it.done }
        add(MenuItem.Action(t("player.subs"), (if (pods.subs.size + saved > 0) "${pods.subs.size + saved} " else "") + "›", id = "podcasts", onPress = a.podcasts))
    }
    OsScreen(t("player.title"), null, t("player.hint"), flash) { OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f)) }
}

/** The popular stations of the country. */
@Composable
fun RadioScreen(popular: List<Station>, loading: Boolean, wheelIndex: Int, press: Int, flash: String?, onRows: (Int) -> Unit, onPlay: (Station) -> Unit) = OsScale {
    val items = popular.map { stationRow(it, onPlay) }.ifEmpty { listOf(MenuItem.Note(t(if (loading) "player.loading" else "player.offline"))) }
    OsScreen(t("player.popular"), null, t("player.hint"), flash) { OsMenu(items, wheelIndex, press, onRows, Modifier.weight(1f)) }
}

/** The genres: a press searches for one, with no typing. */
fun genreItems(find: (String) -> Unit): List<MenuItem> = Genres.shown.map { (_, tag) ->
    val name = t("genre.$tag").replaceFirstChar { it.uppercase() }
    MenuItem.Action(name, "›", id = "genre:$tag") { find(name) }
}

/** What the search found: the best stations, then the podcasts; the rest of the stations opens in place. */
@Composable
fun foundItems(f: PlayerFind, a: ListenActions, open: (Show) -> Unit): List<MenuItem> {
    var all by remember(f.query) { mutableStateOf(false) }
    val subs by Podcasts.state.collectAsState()
    return buildList {
        add(MenuItem.Action("⌕ " + f.query, "›", t("player.again"), id = "find") { askWhatToPlay(a.find) })
        when {
            f.loading -> add(MenuItem.Note(t("player.loading")))
            f.failed -> add(MenuItem.Note(t("player.offline")))
            f.stations.isEmpty() && f.shows.isEmpty() -> add(MenuItem.Note(t("player.nothing")))
        }
        if (f.stations.isNotEmpty()) {
            add(MenuItem.Section(t("player.stations")))
            val few = if (all || f.stations.size <= FEW + 1) f.stations else f.stations.take(FEW)
            few.forEach { add(stationRow(it, a.station)) }
            if (few.size < f.stations.size) add(MenuItem.Action(t("player.all", "n" to f.stations.size - few.size), "›", id = "all") { all = true })
        }
        if (f.shows.isNotEmpty()) {
            add(MenuItem.Section(t("player.podcasts")))
            f.shows.forEach { sh -> add(MenuItem.Action((if (subs.subs.any { it.feed == sh.feed }) "★ " else "") + sh.title, "›", sh.author.uppercase().ifBlank { null }, id = "show:" + sh.feed) { open(sh) }) }
        }
    }
}

private const val FEW = 5
