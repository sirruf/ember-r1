package io.github.sirruf.ember.tools

import io.github.sirruf.ember.accessory.AccKind
import io.github.sirruf.ember.app.MeshView
import io.github.sirruf.ember.app.PodView
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.focus.FocusPhase
import io.github.sirruf.ember.focus.FocusState
import io.github.sirruf.ember.podcast.PodPlay
import io.github.sirruf.ember.radio.RadioState
import io.github.sirruf.ember.recorder.Recording
import java.util.Locale

/** What the open item needs beyond [UiState]: looked up only for the screen that is open. */
class ScreenData(
    val note: (Int) -> Note? = { null }, val recording: (Long) -> Recording? = { null }, val alarm: (Int) -> String? = { null },
    val radio: RadioState = RadioState(), val pod: PodPlay = PodPlay(), val focus: FocusState = FocusState(),
)

/**
 * What is open on the R1 when a question is asked, for the assistant: «это», «этот маршрут», «эта заметка». Goes with
 * the question, is kept nowhere. The text of a note, a recording or a QR goes only while it is open itself; other
 * people's words (MESH), network names, cards and codes never do. In Russian, as the server's prompt is.
 */
object ScreenNow {
    const val MAX = 2500

    fun line(s: UiState, d: ScreenData): String {
        // In the chat: the map it was opened from still means «этот маршрут»; an item left behind does not count.
        val sc = if (s.screen == Screen.Chat && s.chatFrom == Screen.Map) Screen.Map else s.screen
        return listOfNotNull(open(sc, s, d), sound(d)).joinToString("\n").take(MAX)
    }

    private fun open(sc: Screen, s: UiState, d: ScreenData): String? = when (sc) {
        Screen.Map -> "Карта" + (s.mapRoute?.let { ", на ней " + AppTools.routeLine(it) } ?: "") +
            if (s.mapPins.isEmpty()) "" else ". Точки: " + s.mapPins.joinToString("; ") { "${it.label.ifBlank { "без названия" }} (lat ${num(it.lat)}, lon ${num(it.lon)})" }
        Screen.Notes -> s.item?.substringAfter(':')?.toIntOrNull()?.let(d.note)?.let { "Открыта заметка, id ${it.id}. Её текст: «${it.text}»" } ?: "Список заметок"
        Screen.Recorder -> s.recOpen?.let(d.recording)?.let { r ->
            "Открыта запись диктофона «${r.title}»" + (if (r.source.isNotBlank()) " (${r.source})" else "") +
                (if (r.summary.isNotBlank()) ". Выжимка: ${r.summary}" else "") + (if (r.todo.isNotEmpty()) ". Задачи: ${r.todo.joinToString("; ")}" else "") +
                (if (r.text.isNotBlank()) ". Начало текста: «${r.text}»" else "")
        } ?: "Диктофон, список записей"
        Screen.Alarms -> s.item?.substringAfter(':')?.toIntOrNull()?.let(d.alarm)?.let { "Открыт: $it" } ?: "Список будильников"
        Screen.Podcasts -> when (val p = s.pod) {
            is PodView.Open -> "Открыт подкаст «${p.show.title}»" + if (p.show.author.isNotBlank()) " (${p.show.author})" else ""
            PodView.Found -> "Поиск станций и подкастов"
            PodView.Genres -> "Жанры радио"
            PodView.Home -> "Подписки на подкасты"
        }
        Screen.Player -> "Плеер"
        is Screen.Game -> if (sc.kind == io.github.sirruf.ember.app.GameKind.Snake) "Игра «Змейка»" else "Игра 2048"
        Screen.Radio -> "Популярные радиостанции"
        Screen.Focus -> "Фокус (Pomodoro): " + when {
            d.focus.paused -> "на паузе, раунд ${d.focus.round} из ${d.focus.rounds}"
            d.focus.phase == FocusPhase.Idle -> "не запущен, стоит ${d.focus.workMin} мин"
            d.focus.phase == FocusPhase.Break -> "перерыв, раунд ${d.focus.round} из ${d.focus.rounds}"
            else -> "идёт раунд ${d.focus.round} из ${d.focus.rounds}"
        }
        is Screen.Qr -> sc.raw?.let { raw ->
            // A Wi-Fi password, a pairing code and a MESH key stay on the R1.
            if (io.github.sirruf.ember.qr.QrAction.of(raw).let { it is io.github.sirruf.ember.qr.QrAction.Wifi || it is io.github.sirruf.ember.qr.QrAction.Pair || it is io.github.sirruf.ember.qr.QrAction.MeshChannels }) "Открыт QR-код (содержимое личное)"
            else "Открыто содержимое QR-кода: «$raw»"
        } ?: "Последние QR-коды"
        is Screen.Camera -> "Камера"
        Screen.Photos -> if (s.pageEdit) "Открыто фото из галереи" else "Галерея фото"
        Screen.Sms -> when (val v = s.sms) {
            is io.github.sirruf.ember.app.SmsView.Chat -> "Сообщения: открыта переписка SMS с номером ${v.address}"
            io.github.sirruf.ember.app.SmsView.Home -> "Сообщения: список переписок SMS"
            io.github.sirruf.ember.app.SmsView.Contacts -> "Контакты: список"
            is io.github.sirruf.ember.app.SmsView.Contact -> "Контакты: открыт контакт id ${v.id}"
        }
        is Screen.Call -> "Идёт телефонный звонок"
        Screen.Netrunner -> "Сигналы вокруг (Wi-Fi, Bluetooth)"
        is Screen.Device -> if (sc.kind == AccKind.Flipper) "Flipper Zero" else if (s.mesh is MeshView.Chat) "Переписка в MESH" else "MESH"
        Screen.Settings, is Screen.Settings2 -> "Настройки"
        Screen.Clock, Screen.Chat, Screen.Welcome, is Screen.Tour, is Screen.Portal, is Screen.WebLogin -> null
    }

    private fun sound(d: ScreenData): String? {
        val r = d.radio; val p = d.pod
        return when {
            r.playing && r.station != null -> "Играет радио «${r.station.name}»" + (r.track?.let { ", трек «$it»" } ?: "")
            p.playing && p.episode != null -> "Играет подкаст «${p.episode.show}», выпуск «${p.episode.title}»" +
                if (p.episode.summary.isNotBlank()) ". О выпуске: ${p.episode.summary.take(600)}" else ""
            else -> null
        }
    }

    private fun num(v: Double) = "%.5f".format(Locale.ROOT, v)
}
