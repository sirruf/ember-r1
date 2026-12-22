package io.github.sirruf.ember

import io.github.sirruf.ember.ui.I18n
import io.github.sirruf.ember.ui.UiLang
import io.github.sirruf.ember.ui.stringsOf
import io.github.sirruf.ember.ui.t
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The string files: the same keys in every language, the same placeholders, nothing empty. */
class StringsTest {
    private val ph = Regex("\\{[a-zA-Z]+\\}")

    @Test fun everyLanguageHasEveryKeyWithTheSamePlaceholders() {
        val ru = stringsOf(UiLang.Ru)
        for (lang in UiLang.entries) {
            val m = stringsOf(lang)
            assertEquals("keys of ${lang.code}", ru.keys, m.keys)
            for ((k, v) in m) {
                assertTrue("${lang.code}:$k empty", v.isNotBlank())
                assertEquals("${lang.code}:$k placeholders", ph.findAll(ru.getValue(k)).map { it.value }.toSet(), ph.findAll(v).map { it.value }.toSet())
            }
        }
    }

    @Test fun placeholdersAreFilledAndLanguagesSwitch() {
        val was = I18n.lang
        try {
            I18n.lang = UiLang.Ru; assertEquals("Забыть дом?", t("forget.named", "name" to "дом"))
            I18n.lang = UiLang.Es; assertEquals("¿Olvidar casa?", t("forget.named", "name" to "casa"))
            assertEquals("no.such.key", t("no.such.key"))
            // Settings go round all three
            assertEquals(UiLang.En, UiLang.Ru.next()); assertEquals(UiLang.Es, UiLang.En.next()); assertEquals(UiLang.Ru, UiLang.Es.next())
        } finally { I18n.lang = was }
    }

    /** A key in the code with no text would show itself on the screen. */
    @Test fun everyKeyInTheCodeHasAText() {
        val src = listOf("src/main/java", "app/src/main/java").map { java.io.File(it) }.first { it.isDirectory }
        val used = src.walk().filter { it.extension == "kt" && it.parentFile.name != "i18n" && it.name != "I18n.kt" }
            .flatMap { Regex("(?<![A-Za-z0-9_])t\\(\"([^\"$]+)\"").findAll(it.readText()).map { m -> m.groupValues[1] } }.toSet()
        assertTrue(used.size > 700)
        assertEquals(emptySet<String>(), used - stringsOf(UiLang.Ru).keys)
    }

    @Test fun genresAreFoundInEveryLanguage() {
        val was = I18n.lang
        try {
            for (lang in UiLang.entries) { I18n.lang = lang
                io.github.sirruf.ember.radio.Genres.shown.forEach { (_, tag) -> assertEquals(tag, io.github.sirruf.ember.radio.Genres.tag(t("genre.$tag"))) } }
        } finally { I18n.lang = was }
    }
}
