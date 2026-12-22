package io.github.sirruf.ember.tools

import io.github.sirruf.ember.ui.t
import io.github.sirruf.ember.podcast.Episode
import io.github.sirruf.ember.podcast.PodcastPlayer
import io.github.sirruf.ember.podcast.Podcasts
import io.github.sirruf.ember.podcast.Progress
import io.github.sirruf.ember.podcast.Show
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the podcast tools need from the app: the directory and the feeds live on our server. */
interface PodcastSource {
    suspend fun search(q: String): List<Show>
    suspend fun episodes(show: Show): List<Episode>
}

/** podcast_* (server/r1server/chat.py PODCAST_TOOLS). Answers are short Russian text for the model. */
object PodcastTools {
    private val day get() = DateTimeFormatter.ofPattern("d MMM", io.github.sirruf.ember.ui.I18n.lang.locale)

    suspend fun run(name: String, args: JSONObject, src: PodcastSource, zone: ZoneId = ZoneId.systemDefault()): String = withContext(Dispatchers.Main) {
        val p = PodcastPlayer
        val st = Podcasts.state.value
        when (name) {
            "podcast_search" -> {
                val q = args.optString("query").trim()
                if (q.isEmpty()) return@withContext t("podcasttools.error_search_for_what")
                val found = src.search(q)
                Podcasts.setFound(found, q)
                if (found.isEmpty()) t("common.nothing_found")
                else found.take(6).joinToString("\n") { s -> s.title + (s.author.takeIf { it.isNotBlank() }?.let { " — $it" } ?: "") + if (Podcasts.subscribed(s.feed)) t("podcasttools.subscribed") else "" }
            }
            "podcast_episodes" -> {
                val show = findShow(args.optString("show"), src) ?: return@withContext t("podcasttools.error_which_show_nothing")
                val eps = feed(show, src)
                if (eps.isEmpty()) return@withContext t("podcasttools.has_no_episodes", "title" to show.title)
                "${show.title}:\n" + eps.take(args.optInt("limit", 5).coerceIn(1, 10)).mapIndexed { i, e ->
                    t("podcasttools.min", "n" to i + 1, "title" to e.title, "day" to Instant.ofEpochSecond(e.date).atZone(zone).format(day), "min" to e.durationS / 60, "id" to mark(Podcasts.progress(e.id)))
                }.joinToString("\n")
            }
            "podcast_play" -> {
                val showQ = args.optString("show").trim(); val epQ = args.optString("episode").trim()
                if (showQ.isEmpty() && epQ.isEmpty()) {
                    val ep = p.state.value.episode ?: Podcasts.last() ?: Podcasts.unfinished().firstOrNull()
                        ?: return@withContext t("podcasttools.error_nothing_to_continue")
                    p.play(ep); return@withContext t("podcasttools.playing", "show" to ep.show, "title" to ep.title) + at(Podcasts.progress(ep.id))
                }
                val show = findShow(showQ, src) ?: return@withContext t("common.nothing_found")
                val eps = feed(show, src)
                val ep = pickEpisode(eps, epQ, st.progress) ?: return@withContext if (eps.isEmpty()) t("podcasttools.has_no_episodes", "title" to show.title) else t("podcasttools.no_such_episode")
                p.play(ep)
                t("podcasttools.playing_2", "title" to show.title, "titleb" to ep.title) + at(Podcasts.progress(ep.id))
            }
            "podcast_pause" -> if (p.state.value.playing) { p.pause(); t("podcasttools.paused") } else t("podcasttools.the_podcast_is_not")
            "podcast_seek" -> {
                val s = args.optInt("seconds", 0)
                if (p.state.value.episode == null) t("podcasttools.error_no_podcast_on")
                else if (s == 0) t("podcasttools.error_how_many_seconds")
                else { p.seek(s * 1000L); t("podcasttools.at_of", "at" to clock(p.state.value.posMs), "of" to clock(p.state.value.durMs)) }
            }
            "podcast_next" -> {
                val cur = p.state.value.episode ?: return@withContext t("podcasttools.error_no_podcast_on")
                val eps = st.episodes[cur.feed] ?: src.episodes(Show(cur.feed, cur.show)).also { Podcasts.setEpisodes(cur.feed, it) }
                val ep = nextEpisode(eps, cur, st.progress) ?: return@withContext t("podcasttools.no_other_unfinished_episodes")
                p.play(ep); t("podcasttools.playing_3", "title" to ep.title)
            }
            "podcast_status" -> p.state.value.let { s ->
                val ep = s.episode ?: return@let t("podcasttools.no_podcast_has_played")
                (if (s.playing) t("podcasttools.playing_4") else t("podcasttools.paused_2")) + t("podcasttools.of", "show" to ep.show, "title" to ep.title, "at" to clock(s.posMs), "of" to clock(s.durMs)) +
                    (s.sleepAt?.let { t("podcasttools.sleep_timer_min", "n" to maxOf(1, ((it - System.currentTimeMillis() + 30_000) / 60_000).toInt())) } ?: "")
            }
            "podcast_sleep" -> {
                val m = args.optInt("minutes", -1)
                when {
                    m == 0 -> { p.sleepIn(0); t("common.sleep_timer_off") }
                    m !in 1..240 -> t("common.error_minutes_1_240")
                    !p.state.value.playing -> t("podcasttools.error_the_podcast_is")
                    else -> { p.sleepIn(m); t("podcasttools.the_podcast_fades_to", "m" to m) }
                }
            }
            "podcast_subscribe" -> {
                val q = args.optString("show").trim()
                val show = if (q.isEmpty()) p.state.value.episode?.let { e -> st.subs.firstOrNull { it.feed == e.feed } ?: Show(e.feed, e.show) }
                    else findShow(q, src)
                show ?: return@withContext t("podcasttools.error_which_show")
                val off = args.optBoolean("off", false)
                when {
                    off == !Podcasts.subscribed(show.feed) -> if (off) t("podcasttools.not_subscribed_to", "title" to show.title) else t("podcasttools.already_subscribed_to", "title" to show.title)
                    else -> { Podcasts.toggleSub(show); if (off) t("podcasttools.unsubscribed_from", "title" to show.title) else t("podcasttools.subscribed_to", "title" to show.title) }
                }
            }
            else -> t("common.error_no_such_tool")
        }
    }

    /** A subscription whose title matches comes first, then the directory's best hit; empty → the playing show. */
    private suspend fun findShow(q: String, src: PodcastSource): Show? {
        if (q.isBlank()) return PodcastPlayer.state.value.episode?.let { e -> Show(e.feed, e.show) }
        matchSub(Podcasts.state.value.subs, q)?.let { return it }
        return src.search(q).also { if (it.isNotEmpty()) Podcasts.setFound(it, q) }.firstOrNull()
    }

    private suspend fun feed(show: Show, src: PodcastSource): List<Episode> =
        Podcasts.state.value.episodes[show.feed] ?: src.episodes(show).also { Podcasts.setEpisodes(show.feed, it) }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    fun matchSub(subs: List<Show>, q: String): Show? {
        val n = norm(q).takeIf { it.isNotEmpty() } ?: return null
        return subs.firstOrNull { norm(it.title) == n } ?: subs.firstOrNull { norm(it.title).contains(n) || n.contains(norm(it.title)) }
    }

    /**
     * Which episode of a show (newest first): a number is its place in the list, words pick the title that shares most of them,
     * none → the one begun and not finished, else the newest.
     */
    fun pickEpisode(eps: List<Episode>, q: String, progress: Map<String, Progress>): Episode? {
        if (eps.isEmpty()) return null
        val n = norm(q)
        if (n.isEmpty()) return eps.firstOrNull { progress[it.id]?.let { p -> !p.done && p.posMs > 15_000 } == true } ?: eps.first()
        n.toIntOrNull()?.let { return eps.getOrNull(it - 1) }
        if (n in setOf("latest", "newest", "last", "new", "последний", "новый", "новейший", "свежий")) return eps.first()
        val words = n.split(" ").filter { it.length > 1 }.toSet()
        return eps.map { it to norm(it.title).split(" ").count { w -> w in words } }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
    }

    /** The next one to hear after [cur]: a newer one not finished, else an older one not finished. */
    fun nextEpisode(eps: List<Episode>, cur: Episode, progress: Map<String, Progress>): Episode? {
        val i = eps.indexOfFirst { it.id == cur.id }
        val notDone = { e: Episode -> e.id != cur.id && progress[e.id]?.done != true }
        if (i < 0) return eps.firstOrNull(notDone)
        return eps.take(i).lastOrNull(notDone) ?: eps.drop(i + 1).firstOrNull(notDone)
    }

    private fun mark(p: Progress?) = when { p == null -> ""; p.done -> t("podcasttools.finished"); p.posMs > 15_000 -> t("podcasttools.started", "at" to clock(p.posMs)); else -> "" }
    private fun at(p: Progress?) = if (p != null && !p.done && p.posMs > 15_000) t("podcasttools.from", "at" to clock(p.posMs)) else ""

    fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}
