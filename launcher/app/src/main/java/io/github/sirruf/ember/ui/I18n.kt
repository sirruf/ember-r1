package io.github.sirruf.ember.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * Interface language. Russian is the default; English is one tap away in Settings → Язык / Language. All texts are in
 * the string files (ui/i18n): a new language is a new file, a line here and one in [stringsOf].
 */
enum class UiLang(val code: String, val title: String, val locale: Locale) {
    Ru("ru", "Русский", Locale.forLanguageTag("ru")),
    En("en", "English", Locale.ENGLISH),
    Es("es", "Español", Locale.forLanguageTag("es"));

    /** The next language in Settings. */
    fun next(): UiLang = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(code: String?): UiLang = entries.firstOrNull { it.code == code } ?: Ru
    }
}

/** Current language as Compose state: every text read through [t] redraws when it changes. */
object I18n {
    var lang by mutableStateOf(UiLang.Ru)
}

/** The string files: one map per language, the same keys ([io.github.sirruf.ember.ui.i18n]). */
fun stringsOf(lang: UiLang): Map<String, String> = when (lang) {
    UiLang.Ru -> io.github.sirruf.ember.ui.i18n.stringsRu
    UiLang.En -> io.github.sirruf.ember.ui.i18n.stringsEn
    UiLang.Es -> io.github.sirruf.ember.ui.i18n.stringsEs
}

/**
 * A text from the string files by [key], in the current language: `t("sos.handed", "n" to 2)`. A key missing in a
 * language falls back to English, then Russian, then the key itself (a test keeps the files complete).
 */
fun t(key: String, vararg args: Pair<String, Any?>): String {
    var s = stringsOf(I18n.lang)[key] ?: io.github.sirruf.ember.ui.i18n.stringsEn[key] ?: io.github.sirruf.ember.ui.i18n.stringsRu[key] ?: key
    for ((k, v) in args) s = s.replace("{$k}", v.toString())
    return s
}

/** [text] holds the text of [key] in any language (it was made before the language was switched). */
fun saysKey(text: String, key: String): Boolean = UiLang.entries.any { l -> stringsOf(l)[key]?.let { it in text } == true }
