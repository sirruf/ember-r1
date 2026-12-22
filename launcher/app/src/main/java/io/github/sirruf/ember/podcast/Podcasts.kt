package io.github.sirruf.ember.podcast

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/** A podcast (from the directory or a subscription): its RSS feed is its identity. */
data class Show(val feed: String, val title: String, val author: String = "") {
    fun json(): JSONObject = JSONObject().put("feed", feed).put("title", title).put("author", author)
    companion object { fun of(o: JSONObject) = Show(o.getString("feed"), o.getString("title"), o.optString("author")) }
}

data class Episode(val id: String, val feed: String, val show: String, val title: String, val date: Long, val durationS: Int, val url: String, val summary: String = "") {
    fun json(): JSONObject = JSONObject().put("id", id).put("feed", feed).put("show", show).put("title", title).put("date", date)
        .put("duration", durationS).put("url", url).put("summary", summary)
    companion object {
        fun of(o: JSONObject) = Episode(o.getString("id"), o.getString("feed"), o.optString("show"), o.getString("title"), o.optLong("date"),
            o.optInt("duration"), o.getString("url"), o.optString("summary"))
    }
}

/** Where an episode was left: [posMs] of [durMs]; [done] — heard to the end. */
data class Progress(val posMs: Long, val durMs: Long, val done: Boolean = false)

data class PodState(
    val subs: List<Show> = emptyList(),
    /** Episodes of the shows opened (newest first). */
    val episodes: Map<String, List<Episode>> = emptyMap(),
    val progress: Map<String, Progress> = emptyMap(),
    /** Every episode begun or downloaded, by id: «Продолжить» and «Скачано» work without the feed (offline). */
    val known: Map<String, Episode> = emptyMap(),
    /** The last directory search and what was asked. */
    val found: List<Show> = emptyList(),
    val query: String? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

/** Subscriptions, episode lists and where each episode was left. Kept on the R1 only. */
object Podcasts {
    private val _state = MutableStateFlow(PodState())
    val state: StateFlow<PodState> = _state.asStateFlow()
    private lateinit var app: Context
    const val DONE_AT = .97

    fun init(c: Context) {
        if (::app.isInitialized) return
        app = c.applicationContext
        val p = prefs()
        val subs = runCatching { JSONArray(p.getString("subs", "[]")).let { a -> (0 until a.length()).map { Show.of(a.getJSONObject(it)) } } }.getOrDefault(emptyList())
        val eps = runCatching {
            val o = JSONObject(p.getString("episodes", "{}")!!)
            o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> (0 until a.length()).map { Episode.of(a.getJSONObject(it)) } } }
        }.getOrDefault(emptyMap())
        val prog = runCatching {
            val o = JSONObject(p.getString("progress", "{}")!!)
            o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { Progress(it.getLong(0), it.getLong(1), it.optBoolean(2)) } }
        }.getOrDefault(emptyMap())
        val known = runCatching {
            JSONArray(p.getString("known", "[]")).let { a -> (0 until a.length()).map { Episode.of(a.getJSONObject(it)) } }.associateBy { it.id }
        }.getOrDefault(emptyMap())
        _state.value = PodState(subs, eps, prog, known)
    }

    private fun prefs() = app.getSharedPreferences("r1-podcasts", Context.MODE_PRIVATE)

    private fun saveSubs() = prefs().edit().putString("subs", JSONArray().also { a -> _state.value.subs.forEach { a.put(it.json()) } }.toString()).apply()
    private fun saveEpisodes() {
        // Only subscribed shows and the playing one are kept between restarts.
        val keep = _state.value.subs.map { it.feed }.toSet() + listOfNotNull(PodcastPlayer.state.value.episode?.feed)
        val o = JSONObject()
        _state.value.episodes.filterKeys { it in keep }.forEach { (k, v) -> o.put(k, JSONArray().also { a -> v.forEach { a.put(it.json()) } }) }
        prefs().edit().putString("episodes", o.toString()).apply()
    }
    private fun saveProgress() {
        val o = JSONObject()
        // The newest 500 are plenty.
        _state.value.progress.entries.toList().takeLast(500).forEach { (k, v) -> o.put(k, JSONArray().put(v.posMs).put(v.durMs).put(v.done)) }
        prefs().edit().putString("progress", o.toString()).apply()
    }

    fun subscribed(feed: String) = _state.value.subs.any { it.feed == feed }

    fun toggleSub(s: Show): Boolean {
        val on = !subscribed(s.feed)
        _state.update { st -> st.copy(subs = if (on) st.subs + s else st.subs.filterNot { it.feed == s.feed }) }
        saveSubs(); saveEpisodes()
        return on
    }

    fun setFound(list: List<Show>, q: String) = _state.update { it.copy(found = list, query = q, error = null) }
    fun setEpisodes(feed: String, list: List<Episode>) { _state.update { it.copy(episodes = it.episodes + (feed to list)) }; saveEpisodes() }
    fun busy(on: Boolean, error: String? = null) = _state.update { it.copy(loading = on, error = error) }

    fun progress(id: String) = _state.value.progress[id]

    fun setProgress(ep: Episode, posMs: Long, durMs: Long) {
        val id = ep.id
        val done = durMs > 0 && posMs >= durMs * DONE_AT
        val wasDone = _state.value.progress[id]?.done == true
        _state.update { it.copy(progress = it.progress - id + (id to Progress(if (done) 0 else posMs, durMs, done))) }
        remember(ep)
        saveProgress()
        // Heard: the file is not needed any more (the playing one goes when it ends: the player still reads it).
        if (done && !wasDone && PodcastPlayer.state.value.episode?.id != id) Downloads.delete(ep)
    }

    /** Keep the episode itself (the newest 200), so it can be continued or played from its file offline. */
    fun remember(ep: Episode) {
        if (_state.value.known[ep.id] == ep && _state.value.known.keys.lastOrNull() == ep.id) return
        _state.update { it.copy(known = (it.known - ep.id + (ep.id to ep)).entries.toList().takeLast(200).associate { e -> e.key to e.value }) }
        prefs().edit().putString("known", JSONArray().also { a -> _state.value.known.values.forEach { a.put(it.json()) } }.toString()).apply()
    }

    /** The episode played last (the player shows it after a restart). */
    fun last(): Episode? = prefs().getString("last", null)?.let { runCatching { _state.value.known[it] }.getOrNull() }
    fun setLast(ep: Episode) { remember(ep); prefs().edit().putString("last", ep.id).apply() }

    /** Episodes begun and not finished, the last played first (for «Продолжить»). */
    fun unfinished(): List<Episode> {
        val s = _state.value
        val all = s.episodes.values.flatten().associateBy { it.id } + s.known
        return s.progress.entries.reversed().filter { !it.value.done && it.value.posMs > 15_000 }.mapNotNull { all[it.key] }
    }
}
