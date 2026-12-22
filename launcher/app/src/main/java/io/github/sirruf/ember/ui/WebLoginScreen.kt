package io.github.sirruf.ember.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.app.WebAsk

/**
 * A browser asks to be let in to the server's owner page: the same number must be on that page. The button lets it in,
 * back refuses.
 */
@Composable
fun WebLoginScreen(base: String, ask: WebAsk, flash: String?, onPress: () -> Unit) = OsScale {
    val hint = when (ask) { is WebAsk.Ready -> t("weblogin.hint"); is WebAsk.Failed -> t("weblogin.close"); else -> null }
    OsScreen(t("weblogin.title"), null, hint, flash) {
        OsText(base.substringAfter("://"), OsType.Label, color = Os.Bone, lines = 2)
        when (ask) {
            WebAsk.Loading -> OsText(t("weblogin.loading"), OsType.Body, color = Os.Ash)
            WebAsk.Sending -> OsText(t("weblogin.sending"), OsType.Body, color = Os.Ash)
            is WebAsk.Failed -> OsText(ask.why, OsType.Body, color = Os.Bone, lines = 6)
            is WebAsk.Ready -> {
                OsText(listOf(ask.browser, countryName(ask.country)).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { t("weblogin.unknown") },
                    OsType.Data, color = Os.Ash, lines = 2)
                Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    OsText(ask.number.toString(), OsType.Clock, color = Os.Bone)
                    OsText(t("weblogin.same"), OsType.Body, Modifier.padding(top = 10.dp), color = Os.Bone, lines = 3)
                }
                OsRow(t("weblogin.in"), selected = true, value = "›") { onPress() }
            }
        }
    }
}

private fun countryName(code: String): String = if (code.length == 2) java.util.Locale("", code).getDisplayCountry(I18n.lang.locale) else ""
