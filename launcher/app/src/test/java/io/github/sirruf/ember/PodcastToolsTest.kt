package io.github.sirruf.ember

import io.github.sirruf.ember.podcast.Episode
import io.github.sirruf.ember.podcast.Progress
import io.github.sirruf.ember.podcast.Show
import io.github.sirruf.ember.tools.PodcastTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PodcastToolsTest {
    private fun ep(id: String, title: String) = Episode(id, "f", "Radiolab", title, 0, 3600, "u")
    private val eps = listOf(ep("e1", "Don't Open the Box"), ep("e2", "Terrestrials: The Dark"), ep("e3", "The Flight Before Christmas"), ep("e4", "Bliss"))

    @Test fun showFromSubscriptions() {
        val subs = listOf(Show("a", "Science Vs"), Show("b", "Radiolab"))
        assertEquals("b", PodcastTools.matchSub(subs, "radiolab")?.feed)
        assertEquals("a", PodcastTools.matchSub(subs, "Science vs.")?.feed)
        assertEquals("b", PodcastTools.matchSub(subs, "the radiolab podcast")?.feed)
        assertNull(PodcastTools.matchSub(subs, "history"))
        assertNull(PodcastTools.matchSub(subs, " "))
    }

    @Test fun episodeByNumberWordsOrDefault() {
        assertEquals("e1", PodcastTools.pickEpisode(eps, "", emptyMap())?.id)
        assertEquals("e3", PodcastTools.pickEpisode(eps, "", mapOf("e3" to Progress(60_000, 3_600_000)))?.id)
        assertEquals("e1", PodcastTools.pickEpisode(eps, "", mapOf("e3" to Progress(5_000, 3_600_000)))?.id)
        assertEquals("e2", PodcastTools.pickEpisode(eps, "2", emptyMap())?.id)
        assertNull(PodcastTools.pickEpisode(eps, "9", emptyMap()))
        assertEquals("e1", PodcastTools.pickEpisode(eps, "последний", mapOf("e3" to Progress(60_000, 3_600_000)))?.id)
        assertEquals("e3", PodcastTools.pickEpisode(eps, "flight christmas", emptyMap())?.id)
        assertNull(PodcastTools.pickEpisode(eps, "zebra", emptyMap()))
        assertNull(PodcastTools.pickEpisode(emptyList(), "", emptyMap()))
    }

    @Test fun nextSkipsWhatWasHeard() {
        val heard = mapOf("e2" to Progress(0, 1, done = true))
        assertEquals("e1", PodcastTools.nextEpisode(eps, eps[2], heard)?.id)
        assertEquals("e4", PodcastTools.nextEpisode(eps, eps[0], mapOf("e2" to Progress(0, 1, true), "e3" to Progress(0, 1, true)))?.id)
        assertEquals("e1", PodcastTools.nextEpisode(eps, eps[1], emptyMap())?.id)
        assertNull(PodcastTools.nextEpisode(listOf(eps[0]), eps[0], emptyMap()))
    }

    @Test fun clock() {
        assertEquals("0:24", PodcastTools.clock(24_000))
        assertEquals("1:15:08", PodcastTools.clock(4_508_000))
    }
}

class NoteTagTest {
    @Test fun textMarksAndOldPictograms() {
        io.github.sirruf.ember.ui.I18n.lang = io.github.sirruf.ember.ui.UiLang.Ru
        assertEquals("ПОДКАСТ" to "играет: Radiolab", io.github.sirruf.ember.ui.noteTag(io.github.sirruf.ember.ui.noteLine("podcast", "играет: Radiolab")))
        assertEquals("ПОИСК" to "курс доллара", io.github.sirruf.ember.ui.noteTag("[search] курс доллара"))
        assertEquals("РАДИО" to "играет KEXP", io.github.sirruf.ember.ui.noteTag("\uD83D\uDCFB играет KEXP"))
        assertEquals("MESH" to "отправлено", io.github.sirruf.ember.ui.noteTag("\u25C6 отправлено"))
        assertEquals("СИСТЕМА" to "[odd] x", io.github.sirruf.ember.ui.noteTag("[odd] x"))
    }
}
