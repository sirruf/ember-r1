package io.github.sirruf.ember.radio

/** Radio Browser tags are English: a Russian or Spanish genre word typed or said on the radio screen goes as its tag. */
object Genres {
    private val ru = mapOf(
        "джаз" to "jazz", "рок" to "rock", "поп" to "pop", "классика" to "classical", "классическая" to "classical",
        "новости" to "news", "разговорное" to "talk", "блюз" to "blues", "кантри" to "country", "электроника" to "electronic",
        "хаус" to "house", "техно" to "techno", "транс" to "trance", "эмбиент" to "ambient", "лаунж" to "lounge",
        "чилаут" to "chillout", "релакс" to "relax", "метал" to "metal", "панк" to "punk", "рэп" to "hip-hop", "хип-хоп" to "hip-hop",
        "регги" to "reggae", "соул" to "soul", "фанк" to "funk", "диско" to "disco", "шансон" to "chanson", "ретро" to "retro",
        "детское" to "children", "спорт" to "sports", "юмор" to "comedy", "фолк" to "folk", "латино" to "latin", "инди" to "indie",
        "опера" to "opera", "госпел" to "gospel", "христианское" to "christian", "лофи" to "lofi",
    )

    private val es = mapOf(
        "clásica" to "classical", "clasica" to "classical", "noticias" to "news", "electrónica" to "electronic", "electronica" to "electronic", "humor" to "comedy",
        "infantil" to "children", "deportes" to "sports", "ópera" to "opera", "latina" to "latin", "cristiana" to "christian", "relajante" to "relax", "folclore" to "folk",
    )

    /** «Жанры» in «Плеер»: the ones people look for, by name and tag. */
    val shown: List<Pair<String, String>> = listOf("джаз", "рок", "поп", "классика", "новости", "блюз", "электроника", "лаунж", "эмбиент", "лофи", "соул", "ретро", "хип-хоп", "кантри", "метал", "юмор")
        .map { it to ru.getValue(it) }

    /**
     * The catalogue matches a tag anywhere in a long tag list and sorts by clicks, so in December «jazz» brings a Christmas
     * station first. Stations that are about the genre go first: it in the name, then as their first tag, then the rest.
     */
    fun rank(list: List<Station>, tag: String): List<Station> {
        val t = tag.trim().lowercase().takeIf { it.isNotEmpty() } ?: return list
        return list.sortedBy { s ->
            val tags = s.tags.lowercase().split(',').map { it.trim() }
            when { t in s.name.lowercase() -> 0; tags.firstOrNull() == t -> 1; t in tags -> 2; else -> 3 }
        }
    }

    fun tag(q: String): String {
        val t = q.trim().lowercase()
        return ru[t] ?: es[t] ?: ru.entries.firstOrNull { t.startsWith(it.key.take(4)) && it.key.length >= 4 }?.value ?: t
    }
}
