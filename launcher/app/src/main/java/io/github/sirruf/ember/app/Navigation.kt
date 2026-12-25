package io.github.sirruf.ember.app

import io.github.sirruf.ember.ui.t

import io.github.sirruf.ember.input.R1Event
import io.github.sirruf.ember.accessory.FlipperCodec.Key as K

/** Settings pages, most used first (§8.1 п. 12); the list shows each one's live value on the right. */
enum class SettingsPage(private val key: String, val listed: Boolean = true) {
    Wifi("set.wifi"),
    Bluetooth("set.bt"),
    Sound("set.sound"),
    Display("set.display"),
    Voice("set.voice"),
    Data("set.data"),
    Backup("set.backup"),
    Cellular("set.cell"),
    Server("set.server"),
    Gestures("set.gestures"),
    About("set.about"),
    /** Not in the list: opened from «Связь», back returns there. */
    Apn("set.apn", listed = false),
    /** Not in the list: opened from Wi-Fi and «Связь». */
    Speed("set.speed", listed = false);

    val title: String get() = t(key)

    companion object {
        /** The pages of the Settings list, in order (the wheel's index runs over these). */
        val listed: List<SettingsPage> = entries.filter { it.listed }
    }
}

sealed interface Screen {
    data object Clock : Screen
    data object Settings : Screen
    /** A settings page; back goes to [from] (the first run) or to the settings list. */
    data class Settings2(val page: SettingsPage, val from: Screen? = null) : Screen
    /** The first run: Wi-Fi, the server, the gestures, «Готово». */
    data object Welcome : Screen
    /** The gestures tour: each step waits for its gesture; the tour owns the button (×3 still goes to SOS). */
    data class Tour(val step: TourStep = TourStep.Wheel, val returnTo: Screen = Clock) : Screen
    /** Radio (Radio Browser stations): from the shade. */
    data object Radio : Screen
    /** Voice chat with the assistant (the model the paired server runs): hold anywhere outside a task. */
    data object Chat : Screen
    /** Camera (double press, as rabbitOS «vision»): press takes a photo, wheel flips the lens, double closes. */
    data class Camera(val returnTo: Screen) : Screen
    /** Sign-in page of a Wi-Fi network (hotel, café): the wheel scrolls it, back returns. */
    data class Portal(val returnTo: Screen) : Screen
    /** Alarms, timers and reminders: wheel picks, the button cancels (twice). */
    data object Alarms : Screen
    /** Notes: hold the button to dictate one, or type; wheel picks, the button deletes (twice). */
    data object Notes : Screen
    /** Messages (SMS) and the dialer; [UiState.sms] — the list or one conversation. */
    data object Sms : Screen
    /** A phone call on the line (it comes over any screen; back to [returnTo] when it ends). */
    data class Call(val returnTo: Screen) : Screen
    /** Photos from the camera: wheel picks, the button opens one; in it the wheel flips, the button gives actions. */
    data object Photos : Screen
    /** «Нетраннер»: Wi-Fi, Bluetooth and MESH around; [UiState.hunt] — the one being looked for. */
    data object Netrunner : Screen
    /** The dictaphone: recordings, their transcripts; [UiState.recOpen] — the one being read. */
    data object Recorder : Screen
    /** Pomodoro (its state lives in [io.github.sirruf.ember.focus.Focus]). */
    data object Focus : Screen
    /** A game (its state lives in [io.github.sirruf.ember.game.Games]). */
    data class Game(val kind: GameKind) : Screen
    /** The map: wheel zooms, a finger moves it, the button finds me; [UiState.mapPin] — a point to show. */
    data object Map : Screen
    /** Podcasts (from Radio); [UiState.pod] — which view. */
    data object Podcasts : Screen
    /** A paired accessory (MESH node, Flipper) from its home row. */
    data class Device(val kind: io.github.sirruf.ember.accessory.AccKind) : Screen
    /** «Плеер»: what plays (press — play/stop), Радио ›, Подкасты ›. */
    data object Player : Screen
    /** «Что в QR» ([raw]) or the last scanned codes (null); back goes to [returnTo]. */
    data class Qr(val raw: String?, val returnTo: Screen) : Screen
    /** Sign-in to the server's owner page [base]: the number to compare ([UiState.webAsk]); the press lets the browser in. */
    data class WebLogin(val base: String, val id: String, val returnTo: Screen) : Screen
}

enum class GameKind { Snake, Tiles }

/** Where a sign-in to the owner page is. */
sealed interface WebAsk {
    data object Loading : WebAsk
    data class Ready(val number: Int, val browser: String, val country: String) : WebAsk
    data object Sending : WebAsk
    data class Failed(val why: String) : WebAsk
}

/**
 * Rows of the home deck. The list changes: [Portal] while a Wi-Fi network waits for its sign-in page,
 * accessories (MESH, Flipper) once paired. The selection follows the item, not the position.
 */
enum class DeckId(private val key: String) {
    /** Pinned rows, on top while they have something: the Wi-Fi sign-in, a missed alarm, what plays. */
    Portal("deck.portal"),
    Missed("deck.missed"),
    Playing("deck.playing"),
    Assistant("deck.assistant"),
    Messages("deck.messages"),
    Notes("deck.notes"),
    Recorder("deck.recorder"),
    Alarms("deck.alarms"),
    Focus("deck.focus"),
    Player("deck.player"),
    Netrunner("deck.signals"),
    Photos("deck.photos"),
    Map("deck.map"),
    Mesh("deck.mesh"),
    Flipper("deck.flipper"),
    Snake("deck.snake"),
    Tiles("deck.tiles"),
    /** Groups: a row of the home that opens a smaller list; back returns. */
    Media("deck.media"),
    Air("deck.air"),
    Games("deck.games"),
    System("deck.settings");

    val title: String get() = t(key)
    /** Pinned: drawn apart, above the deck. */
    val pinned: Boolean get() = this == Portal || this == Missed || this == Playing

    companion object {
        val base = listOf(Assistant, Messages, Notes, Alarms, Player, Photos, Recorder, Focus, Netrunner, Map, Snake, Tiles, System)
        /** What each group holds, in its order; Mesh and Flipper only while paired (they are in the deck then). */
        val groups = mapOf(Media to listOf(Photos, Recorder, Focus), Air to listOf(Netrunner, Map, Mesh, Flipper), Games to listOf(Snake, Tiles))
        fun groupOf(d: DeckId): DeckId? = groups.entries.firstOrNull { d in it.value }?.key
        /** The rows the home shows: the top with each group as one row where its first member stands, or a group's own. */
        fun rows(deck: List<DeckId>, group: DeckId?): List<DeckId> =
            if (group != null) groups[group].orEmpty().filter { it in deck }
            else deck.fold(emptyList()) { acc, d -> val g = groupOf(d); if (g == null) acc + d else if (g in acc) acc else acc + g }
        /** The deck for what is there now: the sign-in prompt on top, the accessories at the end before the settings. */
        fun of(portal: Boolean, accessories: Set<io.github.sirruf.ember.accessory.AccKind> = emptySet()): List<DeckId> =
            listOfNotNull(Portal.takeIf { portal }) + base.dropLast(1) + listOfNotNull(
                Mesh.takeIf { io.github.sirruf.ember.accessory.AccKind.Mesh in accessories },
                Flipper.takeIf { io.github.sirruf.ember.accessory.AccKind.Flipper in accessories }) + System
        /** [base] with the rows that come and go: a missed alarm and the player, under the sign-in prompt. */
        fun pin(base: List<DeckId>, missed: Boolean, playing: Boolean): List<DeckId> {
            val b = base.filter { it != Missed && it != Playing }
            val top = b.takeWhile { it == Portal }
            return top + listOfNotNull(Missed.takeIf { missed }, Playing.takeIf { playing }) + b.drop(top.size)
        }
    }
}

/** Steps of the gestures tour, in order; [Info] steps go on by a press. */
enum class TourStep(val waits: R1Event?) {
    Wheel(null), Press(R1Event.Press), Double(R1Event.Double), Hold(R1Event.LongStart), Top(null), Panel(R1Event.Press), Sos(R1Event.Press), Done(R1Event.Press);
    val key: String get() = "tour." + name.lowercase()
}

/** Rows of the shade (swipe down from the top), in wheel order; [Log] is there only when it has something. */
enum class ShadeRow { Brightness, Volume, Wifi, Offline, Sleep, Log }

/** A notification kept for the shade: when, what, and the MESH chat it opens (if any). */
data class LogEntry(val at: Long, val text: String, val mesh: String? = null)

sealed interface ListenPhase {
    data class Recording(val partial: String) : ListenPhase
    /** [refine]: the server's clean pass of the on-device draft (null — not asked). */
    data class Confirm(val text: String, val refine: Refine? = null) : ListenPhase
}

enum class Refine { Working, Done, Failed }

/** Where in MESH: the list (channels, direct, radar), one conversation («c:0», «d:<num>»), the radar. */
sealed interface MeshView {
    data object Home : MeshView
    data class Chat(val key: String) : MeshView
    data object Radar : MeshView
}

/** Where in Messages: the list (conversations, «Набрать номер», «Новое сообщение») or one conversation with a number. */
sealed interface SmsView {
    data object Home : SmsView
    data class Chat(val address: String) : SmsView
    /** The address book; one person ([UiState.item] — the number whose menu is open). */
    data object Contacts : SmsView
    data class Contact(val id: Long) : SmsView
}

/**
 * One chat entry: [mine] — the person's question, else the assistant; [failed] — the turn got no answer.
 * [api] — raw message for the model (tool calls and the device's tool results); [hidden] ones are not shown,
 * [note] ones show as a small line (what a tool did: «будильник поставлен на 07:30»).
 */
data class ChatMsg(
    val mine: Boolean,
    val text: String,
    val failed: Boolean = false,
    val api: String? = null,
    val hidden: Boolean = false,
    val note: Boolean = false,
    /** A camera photo sent with this question (file on the R1). */
    val photo: String? = null,
    /** Asked with no link: it waits ([QUEUE_TTL_MS], at most [QUEUE_MAX]) and goes when the link is back. */
    val queuedAt: Long? = null,
)

/** The offline queue: a question waits 10 minutes at most, three at most. */
const val QUEUE_TTL_MS = 10 * 60_000L
const val QUEUE_MAX = 3

/** Where the person's last question starts in the feed (-1: none). */
internal fun isQuestion(m: ChatMsg) = m.mine && m.api == null && !m.hidden && !m.note
internal fun lastQuestion(chat: List<ChatMsg>): Int = chat.indexOfLast(::isQuestion)

data class ChatUndo(val chat: List<ChatMsg>, val summary: String?)

data class UiState(
    val screen: Screen = Screen.Clock,
    val settingsIndex: Int = 0,
    /** Wheel position on a settings page (the screen clamps it to its rows) and a counter of button presses there. */
    val pageIndex: Int = 0,
    val pagePress: Int = 0,
    /** Points for the map (map_show, map_route's end), until others come. */
    val mapPins: List<io.github.sirruf.ember.ui.MapPin> = emptyList(),
    /** A route on the map (map_route); a new map_show clears it. */
    val mapRoute: io.github.sirruf.ember.ui.MapRoute? = null,
    /** How many wheel-selectable rows the open page has (it reports them). */
    val pageRows: Int = 0,
    /**
     * The rows of the open page by id ([pageRoute] — the route they belong to): the selection follows the id when the
     * list changes, and a press runs the row it was on ([Effect.RunRow]). [pageDanger]: rows asking a second press
     * ([confirm] — the one asking now). [pageIndex] −1 is the header «‹ Title»: a press there goes back.
     */
    val pageIds: List<String> = emptyList(),
    val pageDanger: Set<String> = emptySet(),
    val pageRoute: String? = null,
    val confirm: String? = null,
    /** The row each route was on when it was left; [restoreRoute] — the route «back» returns to (it gets its row again). */
    val selMemory: Map<String, String> = emptyMap(),
    val restoreRoute: String? = null,
    /**
     * An item open on a list screen (Notes: «note:12», Alarms: «alarm:3»): its own view. [itemMenu] — the short menu the
     * press opens on an item, a recording or a photo («‹ Назад», «Удалить», …).
     */
    val item: String? = null,
    val itemMenu: Boolean = false,
    /** The dictaphone holds the microphone: a hold says so instead of starting the voice. */
    val recBusy: Boolean = false,
    /** The person moved the selection on this page: a late list (stations loading) no longer jumps to the page's focus. */
    val pageTouched: Boolean = false,
    /** A slider on the page is being moved by the wheel; [pageNudge] counts wheel steps (+ up, − down). */
    val pageEdit: Boolean = false,
    val pageNudge: Int = 0,
    val listen: ListenPhase? = null,
    /** Quick panel over any screen; [shadeIndex] — the row the wheel is on. */
    val shade: Boolean = false,
    val shadeIndex: Int = 0,
    /** The wheel changes the selected scale (brightness, volume); off — the wheel walks the rows. */
    val shadeEdit: Boolean = false,
    /** The radio or a podcast is loaded (playing or paused): the home has its «Играет» row. */
    val playerOn: Boolean = false,
    /**
     * The player sheet at the bottom of any screen. The voice panel covers it: while [voice] is on it waits under it and
     * comes back as it was. The shade, SOS, a ringing alarm and another screen close it ([reduce]).
     */
    val player: SheetAt = SheetAt.Closed,
    /** Notifications, newest first (at most [LOG_MAX]); [logIndex] — the one the wheel is on in the shade. */
    val log: List<LogEntry> = emptyList(),
    val logIndex: Int = 0,
    /** Camera: lens facing and a counter of shutter presses (the camera view reacts to it). */
    val cameraFront: Boolean = false,
    val cameraShots: Int = 0,
    /** A QR the camera sees now (the button acts on it, the wheel hides it). */
    val cameraQr: String? = null,
    val webAsk: WebAsk = WebAsk.Loading,
    /** The QR's action asks a second press (pairing, a reminder from an event). */
    val cameraQrArmed: Boolean = false,
    /**
     * The last shot: a thumbnail for 3 s ([cameraThumb]); the wheel selects it ([cameraThumbSel]), the press opens its
     * menu ([cameraMenu]: translate, ask, delete). [cameraHold]: hold froze the frame for a question about it.
     */
    val cameraLast: String? = null,
    val cameraThumb: Boolean = false,
    val cameraThumbSel: Boolean = false,
    val cameraMenu: Boolean = false,
    val cameraHold: Boolean = false,
    /** Chat: the conversation, whether an answer is on its way, and how far the wheel scrolled up (0 = newest). */
    val chat: List<ChatMsg> = emptyList(),
    val chatBusy: Boolean = false,
    val chatScroll: Int = 0,
    /** Photo taken from the chat, waiting to go with the next question. */
    val chatPhoto: String? = null,
    /** «Новый чат» asked once: the next press (while its note is up) clears the chat; anything else forgets it. */
    /**
     * The voice panel over [screen] (hold anywhere but the chat): the question and the answer of this conversation,
     * from [voiceStart] in [chat]. The wheel and the press belong to it until it closes.
     */
    val voice: Boolean = false,
    val voiceStart: Int = 0,
    /** The panel is on its way up to the whole screen; there it becomes the chat ([UiEvent.VoiceLanded]). */
    val voiceFull: Boolean = false,
    /** The assistant itself started the radio or a podcast in this panel: closing by itself, it gives way to the mini-player. */
    val voicePlays: Boolean = false,
    /** Its answer is already on the map under the panel: the panel leaves sooner. */
    val voiceShown: Boolean = false,
    /** Where the chat was opened from: «back» goes there. */
    val chatFrom: Screen? = null,
    /** The question being answered: a reply for an older one (cancelled, or a new question asked) is dropped. */
    val chatTurn: Int = 0,
    /** The chat's menu (the press in the chat): open map, repeat, type, cancel, retry, new chat. */
    val chatMenu: Boolean = false,
    /** «Убрать вопрос»: the list of the person's questions, newest first. */
    val chatPick: Boolean = false,
    /** «Новый чат» just cleared this: the press brings it back (a few seconds, or until the next question). */
    val chatUndo: ChatUndo? = null,
    /** The assistant offered a map: «Открыть карту ›» (it no longer jumps there by itself). */
    val chatOffer: UiEvent.MapShow? = null,
    /** «Напечатать» from the chat menu: the field opens its keyboard when this changes. */
    val chatType: Int = 0,
    /**
     * The assistant asked to delete something (an alarm, a memory, a place, a note): the question shown in the chat.
     * Nothing is deleted until the press; the wheel, a hold or leaving the chat says no.
     */
    val toolAsk: String? = null,
    /** Summary of the part of the chat that was compacted away (goes to the model with every question). */
    val chatSummary: String? = null,
    /** The question on its way was spoken: speak the answer (when that is on). */
    val chatByVoice: Boolean = false,
    /** Wheel steps on the Wi-Fi sign-in page (+ down, − up): the page scrolls by the change. */
    val portalWheel: Int = 0,
    /** Home deck: its rows and the one the wheel is on. */
    val deck: List<DeckId> = DeckId.base,
    /** The group open on the home (Media, Air), or null for the top; [deckIndex] counts [home]'s rows. */
    val deckGroup: DeckId? = null,
    val deckIndex: Int = 0,
    /** The deck's seam: at an end the first click stops there (with the edge sound), the next one goes round. ±1 — which end. */
    val deckSeam: Int = 0,
    /** A missed alarm waits on the home (a pinned row) until the alarms are opened. */
    val missedOn: Boolean = false,
    /** Short note after an action («Отправлено»), cleared by the next event. */
    val flash: String? = null,
    val mesh: MeshView = MeshView.Home,
    val sms: SmsView = SmsView.Home,
    /** MESH SOS countdown on screen (5 s; any button, tap or swipe cancels). */
    val sos: Boolean = false,
    /** Why MESH does not open now («BLUETOOTH ВЫКЛЮЧЕН», «УЗЕЛ НЕ НА СВЯЗИ»); null — it opens. */
    val meshBlock: String? = null,
    /** Netrunner: the signal being hunted («теплее/холоднее»), null — the list. */
    val hunt: String? = null,
    /** Dictaphone: the recording whose transcript is open, null — the list. */
    val recOpen: Long? = null,
    /** The lists inside «Плеер»: subscriptions, the genres, what was found, one show; [podBack] — the ones to go back through. */
    val pod: PodView = PodView.Home,
    val podBack: List<PodView> = emptyList(),
    /** Flipper remote (pageEdit on its screen): the wheel walks ←→ instead of ↑↓. */
    val flipAxis: Boolean = false,
    /** Flipper → «Карты» (NFC / RFID reads). */
    val flipCards: Boolean = false,
) {
    /** The rows the home shows now: the top, or the open group's. */
    val home: List<DeckId> get() = DeckId.rows(deck, deckGroup)
}

/** Everything that changes the UI: hardware, touch and speech. */
sealed interface UiEvent {
    data class Hw(val event: R1Event) : UiEvent
    data class TapSettings(val index: Int) : UiEvent
    /** Swipe left (rabbitOS «close»), Esc/Back key, tap on «‹ Title». */
    data object SwipeBack : UiEvent
    data object SwipeUp : UiEvent
    /** The player sheet was let go at this stop (pulled up from the bottom edge, or down), or a tap put it there. */
    data class PlayerAt(val at: SheetAt) : UiEvent
    data object SwipeDown : UiEvent
    data class TapShade(val row: ShadeRow) : UiEvent
    /** The shade's scale was left alone a while: the wheel walks the rows again. */
    data object ShadeEditOff : UiEvent
    /**
     * The page's rows. With [ids] (and the [route] they were drawn for: a late report of another route is dropped) the
     * reducer keeps the selection on its row, knows which rows ask a second press ([danger]) and where to start
     * ([focus]: the playing station, …).
     */
    data class PageRows(val count: Int, val ids: List<String>? = null, val route: String? = null,
                        val danger: Set<String> = emptySet(), val focus: String? = null) : UiEvent
    /** The «press again» question ran out of time. */
    data object ConfirmExpire : UiEvent
    /** Open an item of the list screen (its row's action); [menu]: straight into its menu, [edit]: with its value under the wheel. */
    data class OpenItem(val id: String, val menu: Boolean = false, val edit: Boolean = false) : UiEvent
    /** The open item is gone (deleted): back to the list. */
    data object CloseItem : UiEvent
    /** The assistant's dangerous tool waits for the press ([UiState.toolAsk]); null — gone (done, refused, expired). */
    data class ToolAsk(val question: String?) : UiEvent
    /** A line for the chat from outside a reply (what a confirmed tool did). */
    data class ChatAdd(val msg: ChatMsg) : UiEvent
    /** The dictaphone took or gave back the microphone. */
    data class RecBusy(val on: Boolean) : UiEvent
    /** A finger on a dangerous row of [route]: the first tap asks, the second runs. */
    data class TapRow(val route: String, val id: String) : UiEvent
    /** The page puts the wheel onto its selected slider, or takes it back. */
    data class PageEdit(val on: Boolean) : UiEvent
    /** A row picked by touch (or the photo open in the viewer): the wheel goes on from it. */
    data class PageSelect(val index: Int) : UiEvent
    data class SpeechPartial(val text: String) : UiEvent
    data class SpeechFinal(val text: String, val refining: Boolean = false) : UiEvent
    /** Clean text from the server; null — none came (offline, timeout): the draft stays. */
    data class SpeechRefined(val text: String?) : UiEvent
    data class SpeechFailed(val reason: String) : UiEvent
    data object ClearFlash : UiEvent
    /** Nothing pressed or touched on the camera for [CAMERA_IDLE_MS]: back to where it was opened from, so the screen can sleep. */
    data object CameraIdle : UiEvent
    /** A short note from outside the reducer (camera «Снято»). */
    /** A pop-up line; [log] — keep it in the shade's notifications, [mesh] — the chat it opens there. */
    data class Note(val text: String, val log: Boolean = false, val mesh: String? = null, val at: Long = System.currentTimeMillis(),
                    val pop: Boolean = true) : UiEvent
    data class TapLog(val index: Int) : UiEvent
    data class Hunt(val id: String?) : UiEvent
    data class RecOpen(val id: Long?) : UiEvent
    /** Podcasts: go to a view (from Radio too). */
    data class Pod(val view: PodView) : UiEvent
    /** Flipper → «Карты». */
    data object FlipCards : UiEvent
    /** The camera saved a photo. */
    data class PhotoTaken(val path: String) : UiEvent
    /** The camera saw a QR (null: it is gone). */
    data class CameraQr(val text: String?) : UiEvent
    data class OpenWebLogin(val base: String, val id: String) : UiEvent
    /** What the server said about the sign-in [id]; null — the browser is in. */
    data class WebAsked(val id: String, val ask: WebAsk?) : UiEvent
    /** «Ask the assistant» on a photo: it goes to the chat as the attachment. */
    data class AskPhoto(val path: String) : UiEvent
    /** Typed question from the chat's text field. */
    data class ChatText(val text: String) : UiEvent
    /** Camera icon in the chat. */
    data object ChatCamera : UiEvent
    /** MESH: open the list, a conversation or the radar. */
    data class MeshOpen(val view: MeshView) : UiEvent
    /** Messages: open the list or a conversation (from anywhere: a notification, «написать» of another app). */
    data class SmsOpen(val view: SmsView) : UiEvent
    /** A call came or was placed: its screen over the one open now. */
    data object CallShow : UiEvent
    /** The call is over: back where it found us. */
    data object CallGone : UiEvent
    /** The SOS countdown ran out: send. */
    data object SosFire : UiEvent
    /** A tap on the SOS countdown: cancel. */
    data object SosCancel : UiEvent
    /** An alarm or timer starts ringing over everything: a recording drops (its release would be swallowed), the shade closes. */
    data object Ring : UiEvent
    data class MeshBlock(val reason: String?) : UiEvent
    /** Drop the attached photo. */
    data object ChatDropPhoto : UiEvent
    /** The oldest [count] entries (starting with [first]) were compacted into [summary]. */
    data class ChatCompacted(val count: Int, val first: ChatMsg, val summary: String, val note: String) : UiEvent
    /** Assistant's answer; null text — no answer ([error] says why). */
    data class ChatReply(val text: String?, val error: String? = null, val extra: List<ChatMsg> = emptyList(), val turn: Int? = null) : UiEvent
    /** Chat menu rows (run by the reducer, they change the conversation). */
    data object ChatCancel : UiEvent
    /** No link for this turn's question: it waits in the queue. */
    data class ChatQueued(val turn: Int, val at: Long) : UiEvent
    /** The link is back: the questions still fresh go now, the stale ones are marked. */
    data class ChatFlush(val now: Long) : UiEvent
    data object ChatRetry : UiEvent
    data object ChatClear : UiEvent
    data object ChatPick : UiEvent
    /** «Убрать вопрос»: the question at [at] in the feed and its answer (all up to the next question) go; the press in 6 s brings them back. */
    data class ChatDrop(val at: Int) : UiEvent
    data object ChatUndoExpire : UiEvent
    data object ChatTypeOpen : UiEvent
    data object ChatOpenOffer : UiEvent
    data object ChatRepeat : UiEvent
    /** The assistant wants to show a map: an offer in the chat / the panel. */
    data class ChatOffer(val map: MapShow) : UiEvent
    /** The voice panel has shown its whole answer long enough: it closes. */
    data object VoiceClose : UiEvent
    /** The finger put the voice panel to this stop (or a tap on its handle, or above it). */
    data class VoiceAt(val at: SheetAt) : UiEvent
    /** The panel has covered the screen: the chat takes its place. */
    data object VoiceLanded : UiEvent
    /** A tool of the assistant started the sound while answering question [turn]. */
    data class VoicePlays(val turn: Int) : UiEvent
    /** The shot's thumbnail went (3 s), or the shot was deleted from its menu. */
    data object CameraThumbGone : UiEvent
    /** «Перевести» in a shot's menu: the photo goes to the assistant, the answer comes in the voice panel. */
    data class CameraTranslate(val path: String) : UiEvent
    /** Open «Что в QR» for this text (null — the list of the last codes). */
    data class OpenQr(val raw: String?) : UiEvent
    /** A photo row in the grid: open it. */
    data class OpenPhoto(val index: Int) : UiEvent
    /** «Спросить ассистента» on «Что в QR»: the text goes to the chat as a question. */
    data class AskQr(val raw: String) : UiEvent
    /** The home deck has new rows (a network waits for sign-in, an accessory paired or forgotten). */
    data class Deck(val items: List<DeckId>) : UiEvent
    /** Tap on a deck row. */
    data class TapDeck(val item: DeckId) : UiEvent
    /** The assistant opens an app (open_app): a deck item, or podcasts, the Flipper's air and cards, the camera. */
    data class OpenApp(val app: String) : UiEvent
    /** The players have something (or not): the home's «Играет» row comes and goes. */
    data class PlayerOn(val on: Boolean) : UiEvent
    data class MissedOn(val on: Boolean) : UiEvent
    /** map_show / map_route: the map opens on these points (and the route). */
    data class MapShow(val pins: List<io.github.sirruf.ember.ui.MapPin>, val route: io.github.sirruf.ember.ui.MapRoute? = null) : UiEvent
    /** Open the Wi-Fi sign-in page (home pill, Wi-Fi page). */
    data object OpenPortal : UiEvent
    /** The first run: shown once on a device that is not paired yet. */
    data object OpenWelcome : UiEvent
    /** The gestures tour (from the first run or Settings → Жесты). */
    data object OpenTutorial : UiEvent
    /** A settings page from the first run; back returns to it. */
    data class WelcomePage(val page: SettingsPage) : UiEvent
    /** A page opened from another settings page (Связь → Точка доступа); back returns to that one. */
    data class SubPage(val page: SettingsPage) : UiEvent
    data object WelcomeDone : UiEvent
    /** The network got internet ([ok]) or went away: the sign-in page closes. */
    data class PortalDone(val ok: Boolean) : UiEvent
}

sealed interface Effect {
    data object StartListening : Effect
    data object StopListening : Effect
    data object CancelListening : Effect
    /** Quick-panel action: brightness/volume one step up (+1) or down (−1); Wi-Fi on (+1), off (−1), toggle (0). */
    data class Shade(val row: ShadeRow, val delta: Int = 1) : Effect
    /** What plays pauses, what is paused plays on. */
    data object PlayPause : Effect
    /** Ask the assistant; history ends with the person's question. */
    /** [lateMin]: the question waited offline this long (the model is told not to act on times without asking). */
    data class Chat(val history: List<ChatMsg>, val turn: Int = 0, val lateMin: Int = 0) : Effect
    /** «Погасить экран» in the shade. */
    data object SleepNow : Effect
    /** Say the last answer again. */
    data class SpeakLast(val text: String) : Effect
    /** Read the assistant's answer aloud. */
    data class Speak(val text: String) : Effect
    /** A dictated note to keep. */
    data class SaveNote(val text: String) : Effect
    /** A contact QR (vCard / MECARD) with a number: into Contacts, all its numbers. */
    data class SaveContact(val raw: String) : Effect
    /** The first run is over (or was not needed): it does not come back. */
    data object Welcomed : Effect
    /** Text into a MESH conversation. */
    data class MeshSend(val key: String, val text: String) : Effect
    /** A text message to a number. */
    data class SmsSend(val address: String, val text: String) : Effect
    /** A QR to act on: Wi-Fi joins, a Meshtastic link adds its channels. */
    data class Qr(val action: io.github.sirruf.ember.qr.QrAction) : Effect
    /** The owner page: ask about the sign-in ([ok] null), let it in or refuse. */
    data class Web(val base: String, val id: String, val ok: Boolean?) : Effect
    /** MESH SOS: position and status to every channel, again every 5 min until someone answers. */
    data object Sos : Effect
    /** A button on the paired Flipper Zero. */
    data class Flipper(val key: io.github.sirruf.ember.accessory.FlipperCodec.Key, val long: Boolean = false) : Effect
    /** Run row [id] of the page drawn for [route] (the one the press was on, not the one selected later). */
    /** The person answered the assistant's «delete …?» ([UiState.toolAsk]). */
    data class ToolAnswer(val yes: Boolean) : Effect
    data class RunRow(val route: String, val id: String) : Effect
}

/**
 * Pure navigation, controls as in rabbitOS 2:
 *  - hold the button → speak (anywhere); double press → camera (double again closes it);
 *  - swipe down → quick panel (brightness, volume, Wi-Fi: the wheel changes, press moves on); up from the bottom edge → the player sheet; swipe up closes the panel;
 *  - swipe left, Esc/Back, «‹ Title» → back;
 *  - Clock (home): the deck — the wheel picks a row, press opens it (volume lives in the quick panel).
 *  - Notes: hold dictates a note (not a chat question).
 *  - Chat: release → the question goes; the wheel while recording cancels.
 *  - Settings: wheel moves, press opens.
 */
fun reduce(s: UiState, e: UiEvent): Pair<UiState, List<Effect>> {
    val (step, fx) = reduceStep(s, e)
    // The frozen camera frame lives as long as the voice panel asking about it.
    val gone = if (!step.voice && (step.voiceFull || step.voicePlays || step.voiceShown)) step.copy(voiceFull = false, voicePlays = false, voiceShown = false) else step
    val held = if (gone.cameraHold && !gone.voice && gone.listen == null) gone.copy(cameraHold = false) else gone
    // One thing at a time: the shade, SOS and another screen close the player sheet.
    val next = if (held.player != SheetAt.Closed && (held.shade || held.sos || held.screen != s.screen)) held.copy(player = SheetAt.Closed) else held
    val from = routeKey(s); val to = routeKey(next)
    if (from == to) {
        // Anything but the press that answers it (or a late report of the rows) drops the «press again» question.
        val keep = next.confirm != null && (e is UiEvent.PageRows || e is UiEvent.Note || e is UiEvent.TapRow || (e is UiEvent.Hw && e.event == R1Event.Press) ||
            e == UiEvent.ClearFlash || e is UiEvent.PlayerOn || e is UiEvent.Deck)
        return (if (next.confirm != null && !keep) next.copy(confirm = null) else next) to fx
    }
    // Another route: its rows are not known yet; the row we were on is remembered for «back». Another screen: no item is open.
    val was = s.pageIds.getOrNull(s.pageIndex)?.takeIf { s.pageRoute == from }
    val left = next.screen::class != s.screen::class || (next.screen is Screen.Device && next.screen != s.screen)
    return next.copy(item = if (left) null else next.item, itemMenu = next.itemMenu && !left,pageRoute = null, pageIds = emptyList(), pageDanger = emptySet(), confirm = null, pageIndex = next.pageIndex.coerceAtLeast(0), pageTouched = false,
        selMemory = if (was != null) next.selMemory + (from to was) else next.selMemory,
        restoreRoute = next.restoreRoute.takeIf { it == to }) to fx
}

/**
 * Where the person is, as a string: the screen and the view inside it. Page reports carry it, so a late one from a
 * screen already left changes nothing; [UiState.selMemory] is keyed by it.
 */
fun routeKey(s: UiState): String = when (val sc = s.screen) {
    is Screen.Settings2 -> "settings/" + sc.page.name
    Screen.Podcasts -> "podcasts/" + when (val p = s.pod) { PodView.Home -> "home"; PodView.Found -> "found"; PodView.Genres -> "genres"; is PodView.Open -> "show:" + p.show.feed }
    is Screen.Device -> "device/" + sc.kind.name + when {
        sc.kind == io.github.sirruf.ember.accessory.AccKind.Mesh -> "/" + when (val m = s.mesh) { MeshView.Home -> "home"; MeshView.Radar -> "radar"; is MeshView.Chat -> "chat:" + m.key }
        s.pageEdit -> "/remote"
        s.flipCards -> "/cards"
        else -> ""
    }
    Screen.Netrunner -> if (s.pageEdit) "netrunner/air" else if (s.hunt != null) "netrunner/hunt" else "netrunner"
    Screen.Recorder -> (s.recOpen?.let { "recorder/$it" } ?: "recorder") + if (s.recOpen != null && s.itemMenu) "/menu" else ""
    Screen.Photos -> if (s.pageEdit) "photos/open" + (if (s.itemMenu) "/menu" else "") else "photos"
    Screen.Notes -> "notes" + itemSuffix(s)
    Screen.Sms -> "sms/" + when (val v = s.sms) {
        SmsView.Home -> "home"
        is SmsView.Chat -> "chat:" + v.address + if (s.itemMenu) "/menu" else ""
        SmsView.Contacts -> "contacts"
        is SmsView.Contact -> "contact:" + v.id + if (s.itemMenu) "/" + s.item else ""
    }
    is Screen.Call -> "call"
    Screen.Alarms -> "alarms" + itemSuffix(s)
    is Screen.Camera -> if (s.cameraMenu) "camera/menu" else "camera"
    is Screen.Qr -> if (sc.raw == null) "qr/list" else "qr/view" + if (s.itemMenu) "/menu" else ""
    is Screen.Portal -> "portal"
    is Screen.WebLogin -> "weblogin"
    Screen.Chat -> if (s.chatPick) "chat/pick" else if (s.chatMenu) "chat/menu" else "chat"
    else -> sc.toString()
}

private fun itemSuffix(s: UiState): String = (s.item?.let { "/$it" } ?: "") + if (s.item != null && s.itemMenu) "/menu" else ""

/** The page reported its rows: keep the selection on its row (or, on arriving, the remembered or the screen's own). */
private fun pageRows(s: UiState, e: UiEvent.PageRows): UiState {
    val route = routeKey(s)
    if (e.route != null && e.route != route) return s // drawn for a route already left
    val ids = e.ids
    if (ids == null) {
        // A page without ids: only the count (a header selection stays).
        if (s.pageRoute == route && s.pageIds.isNotEmpty()) return s
        return s.copy(pageRows = e.count, pageIndex = if (s.pageIndex < 0) -1 else s.pageIndex.coerceIn(0, (e.count - 1).coerceAtLeast(0)))
    }
    val fresh = s.pageRoute != route
    val want = when {
        !fresh && s.pageIndex < 0 -> null
        // Not moved yet and the page's own start row just came (the stations loaded): go there.
        !fresh && !s.pageTouched && e.focus != null && e.focus !in s.pageIds && e.focus in ids -> e.focus
        !fresh -> s.pageIds.getOrNull(s.pageIndex)
        s.restoreRoute == route -> s.selMemory[route] ?: e.focus
        else -> e.focus
    }
    val index = (if (want == HEADER) -1 else null) ?: want?.let { ids.indexOf(it) }?.takeIf { it >= 0 }
        ?: if (s.pageIndex < 0 && !fresh) -1 else s.pageIndex.coerceIn(0, (ids.size - 1).coerceAtLeast(0))
    return s.copy(pageRows = ids.size, pageIds = ids, pageDanger = e.danger, pageRoute = route, pageIndex = index,
        confirm = s.confirm?.takeIf { it in ids && !fresh }, restoreRoute = if (fresh) null else s.restoreRoute)
}

/**
 * An item's menu (the press on a note, an alarm, a recording, a photo): a list; a row may put a value under the wheel
 * ([UiState.pageEdit]: the wheel nudges it, the press is done).
 */
private fun menuHw(s: UiState, ev: R1Event, editing: Boolean = s.pageEdit): Pair<UiState, List<Effect>> = if (editing) when (ev) {
    R1Event.WheelUp -> s.copy(pageNudge = s.pageNudge + 1) to emptyList()
    R1Event.WheelDown -> s.copy(pageNudge = s.pageNudge - 1) to emptyList()
    R1Event.Press -> s.copy(pageEdit = false) to emptyList()
    else -> s to emptyList()
} else when (ev) {
    R1Event.WheelUp -> listWheel(s, -1) to emptyList()
    R1Event.WheelDown -> listWheel(s, +1) to emptyList()
    R1Event.Press -> listPress(s)
    R1Event.Double -> openCamera(s.copy(itemMenu = false))
    R1Event.LongStart -> startListen(s.copy(itemMenu = false))
    else -> s to emptyList()
}

/** An item's own view (a note, a transcript): the wheel reads (up — the text goes up), the press opens its menu. */
private fun viewHw(s: UiState, ev: R1Event, hold: () -> Pair<UiState, List<Effect>>): Pair<UiState, List<Effect>> = when (ev) {
    R1Event.WheelUp -> s.copy(pageNudge = s.pageNudge + 1) to emptyList()
    R1Event.WheelDown -> s.copy(pageNudge = s.pageNudge - 1) to emptyList()
    R1Event.Press -> s.copy(itemMenu = true, pageIndex = 0, pageEdit = false) to emptyList()
    R1Event.Double -> openCamera(s)
    R1Event.LongStart -> hold()
    else -> s to emptyList()
}

/** [UiEvent.PageRows.focus] for a page that opens on its header «‹ Title». */
const val HEADER = "^"

/** The wheel in a list: rows down, and above the first the header «‹ Title» (one more click up there is the edge). */
private fun listWheel(s: UiState, d: Int): UiState =
    s.copy(pageTouched = true, pageIndex = if (d < 0) (s.pageIndex - 1).coerceAtLeast(-1) else (s.pageIndex + 1).coerceAtMost((s.pageRows - 1).coerceAtLeast(0)).coerceAtLeast(0))

/**
 * The press in a list: on the header it goes back; on a row the page reported, it runs that row (a dangerous one asks a
 * second press first); a page that did not report its rows gets the old counter.
 */
private fun listPress(s: UiState): Pair<UiState, List<Effect>> {
    if (s.pageIndex < 0) return back(s.copy(pageIndex = 0))
    val route = routeKey(s)
    val id = s.pageIds.getOrNull(s.pageIndex)?.takeIf { s.pageRoute == route } ?: return s.copy(pagePress = s.pagePress + 1) to emptyList()
    if (id in s.pageDanger && s.confirm != id) return s.copy(confirm = id) to emptyList()
    return s.copy(confirm = null) to listOf(Effect.RunRow(route, id))
}

private fun reduceStep(s: UiState, e: UiEvent): Pair<UiState, List<Effect>> {
    // The hold was refused with a hint (the mic is busy, the speech is still downloading): its release must not wipe it.
    if (s.flash != null && s.listen == null && e is UiEvent.Hw && e.event == R1Event.LongEnd) return s to emptyList()
    val state = if (s.flash != null) s.copy(flash = null) else s
    // A key or a swipe while the panel is still rising: it is the chat already.
    if (state.voiceFull && state.voice && !state.sos && ((e is UiEvent.Hw && e.event != R1Event.LongEnd) || e == UiEvent.SwipeBack)) return reduceStep(voiceChat(state), e)
    if (state.toolAsk != null && e is UiEvent.Hw && ((e.event != R1Event.Press && e.event != R1Event.LongEnd) || (state.screen != Screen.Chat && !state.voice))) {
        val (n, fx) = reduceStep(state.copy(toolAsk = null), e)
        return n.copy(flash = n.flash ?: t("tool.no")) to fx + Effect.ToolAnswer(false)
    }
    return when (e) {
        is UiEvent.Hw -> when {
            // SOS countdown: it runs out on its own (no «×3 — now»: six presses in a pocket must not send); any other button cancels.
            state.sos -> if (e.event == R1Event.Triple || e.event == R1Event.LongEnd) state to emptyList() else sosCancel(state)
            // Three presses: the SOS countdown, from anywhere (it closes the shade and drops a recording).
            e.event == R1Event.Triple -> if (DeckId.Mesh in state.deck)
                state.copy(sos = true, shade = false, shadeEdit = false, listen = null, voice = false) to (if (state.listen is ListenPhase.Recording) listOf(Effect.CancelListening) else emptyList())
                else state to emptyList()
            state.shade -> onShade(state, e.event)
            state.voice -> onVoice(state, e.event)
            state.player != SheetAt.Closed -> onPlayer(state, e.event)
            e.event == R1Event.Back -> back(state)
            else -> onHw(state, e.event)
        }
        // A finger on the SOS countdown cancels it, whatever the gesture.
        UiEvent.SwipeBack, UiEvent.SwipeDown, UiEvent.SwipeUp, UiEvent.SosCancel -> if (state.sos) sosCancel(state) else when (e) {
            UiEvent.SwipeBack -> if (state.shade) state.copy(shade = false) to emptyList() else if (state.voice) onVoice(state, R1Event.Back)
                else if (state.player != SheetAt.Closed) state.copy(player = SheetAt.Closed) to emptyList() else back(state)
            else -> swipe(state, e)
        }
        is UiEvent.PlayerAt -> if (e.at != SheetAt.Closed && !playerAllowed(state)) state to emptyList()
            else state.copy(player = e.at, shade = false, shadeEdit = false) to emptyList()
        is UiEvent.TapShade -> if (state.shade) shadeAction(state, e.row) else state to emptyList()
        UiEvent.ShadeEditOff -> state.copy(shadeEdit = false) to emptyList()
        UiEvent.Ring -> state.copy(shade = false, shadeEdit = false, player = SheetAt.Closed, listen = if (state.listen is ListenPhase.Recording) null else state.listen,
            voice = state.voice && state.listen !is ListenPhase.Recording) to
            (if (state.listen is ListenPhase.Recording) listOf(Effect.CancelListening) else emptyList())
        is UiEvent.PageEdit -> state.copy(pageEdit = e.on) to emptyList()
        UiEvent.SosFire -> if (state.sos) state.copy(sos = false) to listOf(Effect.Sos) else state to emptyList()
        is UiEvent.MeshBlock -> state.copy(meshBlock = e.reason) to emptyList()
        is UiEvent.MeshOpen -> if (state.screen == Screen.Device(io.github.sirruf.ember.accessory.AccKind.Mesh))
            state.copy(mesh = e.view, pageIndex = 0, pageNudge = 0, listen = null) to emptyList() else state to emptyList()
        is UiEvent.SmsOpen -> if (state.screen is Screen.Call) state to emptyList()
            else state.copy(screen = Screen.Sms, sms = e.view, shade = false, pageIndex = 0, pageNudge = 0, pageEdit = false, itemMenu = false,
                listen = null) to if (state.listen is ListenPhase.Recording) listOf(Effect.CancelListening) else emptyList()
        UiEvent.CallShow -> if (state.screen is Screen.Call) state to emptyList()
            else state.copy(screen = Screen.Call(state.screen), shade = false, pageIndex = 0, pageEdit = false, listen = null, voice = false,
                player = if (state.player == SheetAt.Closed) state.player else SheetAt.Mini) to
                if (state.listen is ListenPhase.Recording) listOf(Effect.CancelListening) else emptyList()
        UiEvent.CallGone -> (state.screen as? Screen.Call)?.let { state.copy(screen = it.returnTo, pageIndex = 0) to emptyList() } ?: (state to emptyList())
        is UiEvent.PageSelect -> state.copy(pageIndex = e.index.coerceIn(0, (state.pageRows - 1).coerceAtLeast(0)), confirm = null, pageTouched = true) to emptyList()
        is UiEvent.PageRows -> pageRows(state, e) to emptyList()
        UiEvent.ConfirmExpire -> state.copy(confirm = null) to emptyList()
        is UiEvent.OpenItem -> if (state.screen == Screen.Notes || state.screen == Screen.Alarms || state.screen == Screen.Sms)
            state.copy(item = e.id, itemMenu = e.menu, pageEdit = e.edit, pageIndex = 0, pageNudge = 0) to emptyList() else state to emptyList()
        // Photos: back to the viewer on the photo that was open (the screen moves on if it is gone).
        UiEvent.CloseItem -> if (state.screen == Screen.Sms) state.copy(itemMenu = false, item = null) to emptyList()
            else if (state.screen == Screen.Photos) state.copy(item = null, itemMenu = false, pageIndex = state.item?.toIntOrNull() ?: state.pageIndex) to emptyList()
            else state.copy(item = null, itemMenu = false, pageEdit = false, recOpen = if (state.screen == Screen.Recorder) null else state.recOpen,
                restoreRoute = null) to emptyList()
        is UiEvent.RecBusy -> state.copy(recBusy = e.on) to emptyList()
        is UiEvent.ToolAsk -> state.copy(toolAsk = e.question) to emptyList()
        is UiEvent.ChatAdd -> state.copy(chat = state.chat + e.msg) to emptyList()
        // The question waiting for its answer is dropped: a late reply is ignored (another turn).
        UiEvent.ChatCancel -> if (!state.chatBusy) state to emptyList() else
            state.copy(chatBusy = false, chatTurn = state.chatTurn + 1, chatMenu = false, flash = t("chat.cancelled"),
                chat = state.chat + ChatMsg(false, t("chat.cancelledLine"), failed = true)) to emptyList()
        UiEvent.OpenWelcome -> if (state.screen == Screen.Clock) state.copy(screen = Screen.Welcome, pageIndex = 0) to emptyList() else state to emptyList()
        UiEvent.OpenTutorial -> state.copy(screen = Screen.Tour(TourStep.Wheel, state.screen), listen = null) to emptyList()
        is UiEvent.WelcomePage -> state.copy(screen = Screen.Settings2(e.page, from = Screen.Welcome), pageIndex = 0, pageEdit = false) to emptyList()
        is UiEvent.SubPage -> (state.screen as? Screen.Settings2)?.let { from ->
            state.copy(screen = Screen.Settings2(e.page, from = from), pageIndex = 0, pageEdit = false) to emptyList()
        } ?: (state to emptyList())
        UiEvent.WelcomeDone -> state.copy(screen = Screen.Clock, flash = t("welcome.ready")) to listOf(Effect.Welcomed)
        is UiEvent.ChatQueued -> if (!state.chatBusy || e.turn != state.chatTurn) state to emptyList() else {
            val i = state.chat.indexOfLast { it.mine }
            val chat = state.chat.mapIndexed { k, m -> if (k == i) m.copy(queuedAt = e.at) else m }
            // At most three wait: the oldest one beyond that is dropped.
            val waiting = chat.withIndex().filter { it.value.queuedAt != null }
            val drop = waiting.dropLast(QUEUE_MAX).map { it.index }.toSet()
            state.copy(chatBusy = false, chatByVoice = false, flash = t("chat.queued"),
                chat = chat.mapIndexed { k, m -> if (k in drop) m.copy(queuedAt = null, failed = true) else m }) to emptyList()
        }
        is UiEvent.ChatFlush -> {
            val waiting = state.chat.filter { it.queuedAt != null }
            if (waiting.isEmpty() || state.chatBusy) state to emptyList() else {
                val fresh = waiting.filter { e.now - it.queuedAt!! <= QUEUE_TTL_MS }
                val chat = state.chat.map { m ->
                    when {
                        m.queuedAt == null -> m
                        m in fresh -> m.copy(queuedAt = null)
                        else -> m.copy(queuedAt = null, failed = true) // waited too long: not asked
                    }
                }
                if (fresh.isEmpty()) state.copy(chat = chat + ChatMsg(false, t("chat.queue.expired"), note = true)) to emptyList()
                else {
                    val turn = state.chatTurn + 1
                    val late = ((e.now - fresh.first().queuedAt!!) / 60_000L).toInt()
                    state.copy(chat = chat, chatBusy = true, chatTurn = turn, chatByVoice = false) to
                        listOf(Effect.Chat(chat.filterNot { it.failed }, turn, late))
                }
            }
        }
        UiEvent.ChatRetry -> {
            val q = state.chat.lastOrNull { it.mine }
            if (state.chatBusy || q == null || state.chat.lastOrNull()?.failed != true) state.copy(chatMenu = false) to emptyList()
            else askChat(state.copy(chat = state.chat.subList(0, state.chat.lastIndexOf(q)), chatPhoto = q.photo, chatMenu = false), q.text)
        }
        UiEvent.ChatClear -> if (state.chat.isEmpty()) state.copy(chatMenu = false) to emptyList() else state.copy(
            chatUndo = ChatUndo(state.chat, state.chatSummary), chat = emptyList(), chatSummary = null, chatScroll = 0, chatMenu = false,
            chatOffer = null, chatBusy = false, chatTurn = state.chatTurn + 1, flash = t("chat.cleared")) to emptyList()
        UiEvent.ChatPick -> if (state.chatBusy || lastQuestion(state.chat) < 0) state.copy(chatMenu = false) to emptyList()
            else state.copy(chatMenu = false, chatPick = true, pageIndex = 0) to emptyList()
        is UiEvent.ChatDrop -> {
            val q = state.chat.getOrNull(e.at)
            if (state.chatBusy || q == null || !isQuestion(q)) state.copy(chatPick = false) to emptyList() else {
                val end = (e.at + 1 until state.chat.size).firstOrNull { isQuestion(state.chat[it]) } ?: state.chat.size
                val last = end == state.chat.size
                state.copy(chatUndo = ChatUndo(state.chat, state.chatSummary), chat = state.chat.subList(0, e.at) + state.chat.subList(end, state.chat.size),
                    chatScroll = 0, chatPick = false, chatOffer = if (last) null else state.chatOffer,
                    chatTurn = if (last) state.chatTurn + 1 else state.chatTurn, flash = t("chat.dropped")) to emptyList()
            }
        }
        UiEvent.ChatUndoExpire -> state.copy(chatUndo = null) to emptyList()
        UiEvent.ChatTypeOpen -> state.copy(chatMenu = false, chatType = state.chatType + 1) to emptyList()
        UiEvent.ChatRepeat -> state.copy(chatMenu = false).let { n ->
            n to listOfNotNull(state.chat.lastOrNull { !it.mine && !it.note && !it.hidden && !it.failed }?.let { Effect.SpeakLast(it.text) }) }
        UiEvent.ChatOpenOffer -> state.chatOffer?.let { o ->
            reduceStep(state.copy(chatOffer = null, chatMenu = false, voice = false, chatFrom = null), o) } ?: (state.copy(chatMenu = false) to emptyList())
        // Asked over the map itself: the points and the route go onto it at once, under the panel.
        is UiEvent.ChatOffer -> if (state.screen == Screen.Map && state.voice) state.copy(mapPins = e.map.pins, mapRoute = e.map.route, pageNudge = 0, chatOffer = null, voiceShown = true) to emptyList()
            else if (state.screen == Screen.Chat || state.voice) state.copy(chatOffer = e.map) to emptyList() else reduceStep(state, e.map)
        UiEvent.VoiceClose -> if (state.voice && !state.voiceFull && state.listen == null && state.toolAsk == null) state.copy(voice = false, chatScroll = 0).let { n ->
            // The map that was asked for opens now (closed by the person, it stays an offer in the chat).
            if (state.chatOffer != null) return reduceStep(state, UiEvent.ChatOpenOffer)
            if (state.voicePlays && n.player == SheetAt.Closed && playerAllowed(n)) n.copy(player = SheetAt.Mini) else n } to emptyList() else state to emptyList()
        is UiEvent.VoiceAt -> if (!voicePullable(state)) state to emptyList() else when (e.at) {
            SheetAt.Closed -> reduceStep(state.copy(voiceFull = false), UiEvent.Hw(R1Event.Back))
            else -> state.copy(voiceFull = e.at == SheetAt.Full) to emptyList()
        }
        UiEvent.VoiceLanded -> (if (state.voice && state.voiceFull) voiceChat(state) else state) to emptyList()
        is UiEvent.VoicePlays -> (if (state.voice && e.turn == state.chatTurn) state.copy(voicePlays = true) else state) to emptyList()
        is UiEvent.TapRow -> if (e.route != routeKey(state) || state.pageRoute != e.route || e.id !in state.pageIds) state to emptyList()
            else if (state.confirm == e.id) state.copy(confirm = null) to listOf(Effect.RunRow(e.route, e.id))
            else state.copy(pageIndex = state.pageIds.indexOf(e.id), confirm = e.id) to emptyList()
        is UiEvent.TapSettings -> if (state.screen == Screen.Settings && e.index in SettingsPage.listed.indices) {
            state.copy(settingsIndex = e.index, pageIndex = 0, screen = Screen.Settings2(SettingsPage.listed[e.index]), pageEdit = false) to emptyList()
        } else state to emptyList()
        is UiEvent.SpeechPartial -> if (state.listen is ListenPhase.Recording) {
            state.copy(listen = ListenPhase.Recording(e.text)) to emptyList()
        } else state to emptyList()
        is UiEvent.SpeechFinal -> if (state.listen is ListenPhase.Recording && meshChat(state) != null) {
            if (e.text.isBlank()) state.copy(listen = null, flash = t("navigation.didnt_catch_that")) to emptyList()
            else state.copy(listen = ListenPhase.Confirm(e.text, if (e.refining) Refine.Working else null)) to emptyList()
        } else if (state.listen is ListenPhase.Recording && state.screen == Screen.Notes && !state.voice) {
            when {
                e.text.isBlank() -> state.copy(listen = null, flash = t("navigation.didnt_catch_that")) to emptyList()
                e.refining -> state.copy(listen = ListenPhase.Confirm(e.text, Refine.Working)) to emptyList()
                else -> saveNote(state, e.text)
            }
        } else if (state.listen is ListenPhase.Recording && talks(state)) {
            when {
                e.text.isBlank() -> leaveListen(state, t("navigation.didnt_catch_that")) to emptyList()
                // The question goes on its own — right away, or once the server has cleaned the draft.
                !e.refining -> askChat(state, e.text, byVoice = true)
                else -> state.copy(listen = ListenPhase.Confirm(e.text, Refine.Working)) to emptyList()
            }
        } else state to emptyList()
        is UiEvent.SpeechRefined -> {
            val l = state.listen
            if (l is ListenPhase.Confirm && l.refine == Refine.Working && meshChat(state) != null)
                state.copy(listen = ListenPhase.Confirm(e.text?.takeIf { it.isNotBlank() } ?: l.text, if (e.text != null) Refine.Done else Refine.Failed)) to emptyList()
            else if (l is ListenPhase.Confirm && l.refine == Refine.Working && state.screen == Screen.Notes && !state.voice) saveNote(state, e.text?.takeIf { it.isNotBlank() } ?: l.text)
            else if (l is ListenPhase.Confirm && l.refine == Refine.Working && talks(state)) askChat(state, e.text?.takeIf { it.isNotBlank() } ?: l.text, byVoice = true)
            else state to emptyList()
        }
        is UiEvent.SpeechFailed -> if (meshChat(state) != null && state.listen != null) state.copy(listen = null, flash = t("navigation.not_recognized")) to emptyList()
            else if (talks(state) && state.listen != null) leaveListen(state, t("navigation.not_recognized")) to emptyList()
            else if (state.screen == Screen.Notes && state.listen != null) state.copy(listen = null, flash = t("navigation.not_recognized")) to emptyList()
            else state to emptyList()
        UiEvent.ClearFlash -> state to emptyList()
        UiEvent.CameraIdle -> (state.screen as? Screen.Camera)?.takeIf { state.listen == null && !state.voice && !state.chatBusy }
            ?.let { state.copy(screen = it.returnTo, cameraMenu = false, cameraThumbSel = false, cameraHold = false, cameraQr = null, cameraQrArmed = false) to emptyList() }
            ?: (state to emptyList())
        is UiEvent.Note -> state.copy(flash = if (e.pop) e.text else state.flash,
            log = if (e.log) (listOf(LogEntry(e.at, e.text, e.mesh)) + state.log).take(LOG_MAX) else state.log) to emptyList()
        is UiEvent.FlipCards -> if (state.screen == Screen.Device(io.github.sirruf.ember.accessory.AccKind.Flipper)) state.copy(flipCards = true, pageIndex = 0) to emptyList() else state to emptyList()
        is UiEvent.Pod -> if (state.screen == Screen.Radio || state.screen == Screen.Podcasts || state.screen == Screen.Player)
            state.copy(screen = Screen.Podcasts, pod = e.view, pageIndex = 0,
                podBack = if (state.screen != Screen.Podcasts) emptyList() else if (state.pod == e.view) state.podBack else state.podBack + state.pod) to emptyList() else state to emptyList()
        is UiEvent.RecOpen -> if (state.screen == Screen.Recorder) state.copy(recOpen = e.id, pageNudge = 0, itemMenu = false) to emptyList() else state to emptyList()
        is UiEvent.Hunt -> if (state.screen == Screen.Netrunner) state.copy(hunt = e.id) to emptyList() else state to emptyList()
        is UiEvent.TapLog -> if (state.shade) openLog(state.copy(shadeIndex = ShadeRow.Log.ordinal, logIndex = e.index)) else state to emptyList()
        is UiEvent.OpenWebLogin -> state.copy(screen = Screen.WebLogin(e.base, e.id, (state.screen as? Screen.Camera)?.returnTo ?: state.screen),
            webAsk = WebAsk.Loading, cameraQr = null, shade = false) to listOf(Effect.Web(e.base, e.id, null))
        is UiEvent.WebAsked -> (state.screen as? Screen.WebLogin)?.takeIf { it.id == e.id }?.let { sc ->
            (if (e.ask == null) state.copy(screen = sc.returnTo, flash = t("weblogin.done")) else state.copy(webAsk = e.ask)) to emptyList()
        } ?: (state to emptyList())
        is UiEvent.CameraQr -> if (state.screen is Screen.Camera && !state.cameraHold && !state.cameraMenu && !state.voice)
            // The owner page's sign-in opens at once: there is a number to compare, and the press is still to come.
            (e.text?.let { io.github.sirruf.ember.qr.QrAction.of(it) } as? io.github.sirruf.ember.qr.QrAction.WebLogin)?.let { reduce(state, UiEvent.OpenWebLogin(it.base, it.id)) }
                ?: (state.copy(cameraQr = e.text, cameraQrArmed = false) to emptyList()) else state to emptyList()
        is UiEvent.PhotoTaken -> when {
            // Hold froze this frame: it goes with the question being said.
            state.cameraHold -> state.copy(chatPhoto = e.path, cameraLast = e.path) to emptyList()
            // Shot from the chat: back to it with the photo attached; the next question (voice, text or the button) takes it.
            (state.screen as? Screen.Camera)?.returnTo == Screen.Chat ->
                state.copy(screen = Screen.Chat, chatPhoto = e.path, flash = t("navigation.photo_attached")) to emptyList()
            state.screen is Screen.Camera -> state.copy(cameraLast = e.path, cameraThumb = true, cameraThumbSel = false) to emptyList()
            else -> state to emptyList()
        }
        UiEvent.CameraThumbGone -> if (state.cameraThumbSel && !state.cameraMenu) state to emptyList()
            else state.copy(cameraThumb = false, cameraThumbSel = false, cameraMenu = false) to emptyList()
        is UiEvent.CameraTranslate -> askChat(state.copy(voice = true, voiceStart = state.chat.size, chatPhoto = e.path, cameraMenu = false,
            cameraThumb = false, cameraThumbSel = false), TRANSLATE_PROMPT())
        is UiEvent.OpenQr -> state.copy(screen = Screen.Qr(e.raw, state.screen), itemMenu = false, pageIndex = 0, pageNudge = 0, cameraQr = null) to emptyList()
        is UiEvent.AskQr -> askChat(state.copy(itemMenu = false, chatFrom = state.screen),
            t("navigation.the_qr_code_says", "raw" to e.raw.take(500)))
        is UiEvent.OpenPhoto -> if (state.screen == Screen.Photos) state.copy(pageEdit = true, pageIndex = e.index, pageNudge = 0) to emptyList() else state to emptyList()
        is UiEvent.ChatText -> if (state.screen == Screen.Chat && !state.chatBusy && state.listen == null && e.text.isNotBlank())
            askChat(state, e.text.trim()) else state to emptyList()
        UiEvent.ChatCamera -> if (state.screen == Screen.Chat && state.listen == null) openCamera(state) else state to emptyList()
        UiEvent.ChatDropPhoto -> state.copy(chatPhoto = null) to emptyList()
        is UiEvent.AskPhoto -> state.copy(screen = Screen.Chat, chatPhoto = e.path, chatScroll = 0, pageEdit = false, item = null, itemMenu = false,
            flash = t("navigation.photo_attached")) to emptyList()
        is UiEvent.ChatCompacted -> if (state.chat.size > e.count && state.chat.first() == e.first) state.copy(
            chat = listOf(ChatMsg(false, e.note, note = true)) + state.chat.drop(e.count),
            chatSummary = e.summary.ifBlank { state.chatSummary },
        ) to emptyList() else state to emptyList()
        is UiEvent.ChatReply -> if (!state.chatBusy || (e.turn != null && e.turn != state.chatTurn)) state to emptyList() else state.copy(
            chatByVoice = false,
            chatBusy = false,
            chatScroll = 0,
            chat = state.chat + e.extra + ChatMsg(false, e.text ?: t("chat.noAnswer", "why" to (e.error ?: t("chat.noAnswer.error"))), failed = e.text == null),
        ) to (if (state.chatByVoice && e.text != null) listOf(Effect.Speak(e.text)) else emptyList())
        is UiEvent.Deck -> redeck(state, DeckId.pin(e.items, state.missedOn, state.playerOn)) to emptyList()
        is UiEvent.MissedOn -> redeck(state.copy(missedOn = e.on), DeckId.pin(state.deck, e.on, state.playerOn)) to emptyList()
        is UiEvent.TapDeck -> if (state.screen != Screen.Clock) state to emptyList()
            else if (e.item in state.home) openDeck(state.copy(deckIndex = state.home.indexOf(e.item)), e.item)
            // A row inside a group (the tour, a test): open it as if the group were open.
            else if (e.item in state.deck) DeckId.groupOf(e.item).let { g -> openDeck(state.copy(deckGroup = g, deckIndex = DeckId.rows(state.deck, g).indexOf(e.item).coerceAtLeast(0)), e.item) }
            else state to emptyList()
        is UiEvent.OpenApp -> openApp(state, e.app)
        is UiEvent.PlayerOn -> redeck(state.copy(playerOn = e.on),
            DeckId.pin(state.deck, state.missedOn, e.on)) to emptyList()
        is UiEvent.MapShow -> state.copy(screen = Screen.Map, mapPins = e.pins, mapRoute = e.route, shade = false, listen = null, pageNudge = 0) to emptyList()
        UiEvent.OpenPortal -> if (state.screen is Screen.Portal) state to emptyList()
            else state.copy(screen = Screen.Portal(state.screen), shade = false, portalWheel = 0) to emptyList()
        is UiEvent.PortalDone -> (state.screen as? Screen.Portal)?.let {
            state.copy(screen = it.returnTo, flash = if (e.ok) t("navigation.online") else t("navigation.wi_fi_disconnected")) to emptyList()
        } ?: (state to emptyList())
    }
}

private fun swipe(state: UiState, e: UiEvent): Pair<UiState, List<Effect>> = when (e) {
    UiEvent.SwipeDown -> when {
        state.screen is Screen.Camera -> state to emptyList()
        // While the voice records, the shade would swallow the release of the button.
        state.listen != null || state.sos -> state to emptyList()
        // It opens on the volume, already under the wheel: turn it at once.
        else -> state.copy(shade = true, shadeIndex = ShadeRow.Volume.ordinal, shadeEdit = true) to emptyList()
    }
    UiEvent.SwipeUp -> when {
        state.shade -> state.copy(shade = false) to emptyList()
        else -> state to emptyList()
    }
    else -> state to emptyList()
}

/** A sideways swipe goes back here. Not in a game: there it is a move, and one begun beside the field must not leave it. */
fun swipesBack(s: UiState): Boolean = s.screen !is Screen.Game || gameCovered(s)

/** Something is over the game: it waits. */
fun gameCovered(s: UiState): Boolean = s.shade || s.sos || s.voice || s.listen != null || s.player != SheetAt.Closed

/** Where the bottom edge pulls the player out: not in the camera, not while the voice has the screen, not before the R1 is set up. */
fun playerAllowed(s: UiState): Boolean = s.listen == null && !s.voice && !s.sos && !s.shade &&
    s.screen !is Screen.Camera && s.screen != Screen.Welcome && s.screen !is Screen.Tour

/**
 * The player sheet, short or whole: the wheel is the volume, the press plays or pauses (with nothing to play it opens
 * «Плеер»), back closes it. Hold asks the assistant over it; where a hold dictates into the screen (a note, a MESH
 * chat, the chat), the sheet goes first.
 */
private fun onPlayer(s: UiState, ev: R1Event): Pair<UiState, List<Effect>> {
    val none = emptyList<Effect>()
    return when (ev) {
        R1Event.WheelUp -> s to listOf(Effect.Shade(ShadeRow.Volume, +1))
        R1Event.WheelDown -> s to listOf(Effect.Shade(ShadeRow.Volume, -1))
        R1Event.Press -> if (s.playerOn) s to listOf(Effect.PlayPause) else openApp(s, "player")
        R1Event.Back -> s.copy(player = SheetAt.Closed) to none
        R1Event.Double -> openCamera(s.copy(player = SheetAt.Closed))
        R1Event.LongStart -> onHw(s, ev).let { (n, fx) -> (if (n.voice) n else n.copy(player = SheetAt.Closed)) to fx }
        else -> s to none
    }
}

private fun sosCancel(s: UiState): Pair<UiState, List<Effect>> = s.copy(sos = false, flash = t("sos.cancelled")) to emptyList()

/** Names as in open_app (server/r1server/chat.py APP_TOOLS); MESH and Flipper only when they are in the deck (paired). */
private fun openApp(s0: UiState, app: String): Pair<UiState, List<Effect>> {
    val s = s0.copy(shade = false, listen = null, player = SheetAt.Closed)
    val deck = mapOf("notes" to DeckId.Notes, "recorder" to DeckId.Recorder, "alarms" to DeckId.Alarms, "focus" to DeckId.Focus, "map" to DeckId.Map,
        "player" to DeckId.Player, "netrunner" to DeckId.Netrunner, "signals" to DeckId.Netrunner, "photos" to DeckId.Photos,
        "system" to DeckId.System, "settings" to DeckId.System,
        "mesh" to DeckId.Mesh, "flipper" to DeckId.Flipper, "assistant" to DeckId.Assistant, "messages" to DeckId.Messages, "sms" to DeckId.Messages)
    val flipper = DeckId.Flipper in s.deck
    return when (app) {
        "podcasts" -> s.copy(screen = Screen.Podcasts, pod = PodView.Home, podBack = emptyList(), pageIndex = 0) to emptyList()
        "radio" -> s.copy(screen = Screen.Radio, pageIndex = 0) to emptyList()
        "camera" -> openCamera(s)
        "flipper_air" -> if (flipper) s.copy(screen = Screen.Netrunner, pageIndex = 0, hunt = null, pageEdit = true) to emptyList() else s to emptyList()
        "flipper_cards" -> if (flipper) s.copy(screen = Screen.Device(io.github.sirruf.ember.accessory.AccKind.Flipper), pageIndex = 0, pageEdit = false, flipCards = true) to emptyList() else s to emptyList()
        else -> deck[app]?.takeIf { it !in setOf(DeckId.Mesh, DeckId.Flipper) || it in s.deck }?.let { d ->
            DeckId.groupOf(d).let { g -> openDeck(s.copy(deckGroup = g, deckIndex = DeckId.rows(s.deck, g).indexOf(d).coerceAtLeast(0)), d) }
        } ?: (s to emptyList())
    }
}

private fun openDeck(s: UiState, d: DeckId): Pair<UiState, List<Effect>> = when (d) {
    DeckId.Media, DeckId.Air, DeckId.Games -> s.copy(deckGroup = d, deckIndex = 0, deckSeam = 0) to emptyList()
    DeckId.Portal -> reduce(s, UiEvent.OpenPortal)
    DeckId.Assistant -> s.copy(screen = Screen.Chat, chatScroll = 0) to emptyList()
    DeckId.Mesh -> if (s.meshBlock != null) s.copy(flash = s.meshBlock) to emptyList() else s.copy(screen = Screen.Device(io.github.sirruf.ember.accessory.AccKind.Mesh), mesh = MeshView.Home, pageIndex = 0, pageEdit = false) to emptyList()
    DeckId.Flipper -> s.copy(screen = Screen.Device(io.github.sirruf.ember.accessory.AccKind.Flipper), pageIndex = 0, pageEdit = false, flipCards = false) to emptyList()
    DeckId.Notes -> s.copy(screen = Screen.Notes, pageIndex = 0, pageEdit = false) to emptyList()
    DeckId.Messages -> s.copy(screen = Screen.Sms, sms = SmsView.Home, pageIndex = 0, pageEdit = false, itemMenu = false) to emptyList()
    DeckId.Alarms -> s.copy(screen = Screen.Alarms, pageIndex = 0, pageEdit = false) to emptyList()
    DeckId.Player -> s.copy(screen = Screen.Player, pageIndex = 0) to emptyList()
    DeckId.Playing -> s.copy(player = SheetAt.Mini) to emptyList()
    DeckId.Missed -> s.copy(screen = Screen.Alarms, pageIndex = 0, pageEdit = false) to emptyList()
    DeckId.Photos -> s.copy(screen = Screen.Photos, pageIndex = 0, pageEdit = false) to emptyList()
    DeckId.Netrunner -> s.copy(screen = Screen.Netrunner, pageIndex = 0, hunt = null, pageEdit = false) to emptyList()
    DeckId.Focus -> s.copy(screen = Screen.Focus) to emptyList()
    DeckId.Snake -> s.copy(screen = Screen.Game(GameKind.Snake)) to emptyList()
    DeckId.Tiles -> s.copy(screen = Screen.Game(GameKind.Tiles)) to emptyList()
    DeckId.Map -> s.copy(screen = Screen.Map, pageNudge = 0) to emptyList()
    DeckId.Recorder -> s.copy(screen = Screen.Recorder, pageIndex = 0, recOpen = null, pageEdit = false) to emptyList()
    DeckId.System -> s.copy(screen = Screen.Settings) to emptyList()
}

private fun saveNote(s: UiState, text: String): Pair<UiState, List<Effect>> =
    s.copy(listen = null, pageIndex = 0, flash = t("navigation.note_saved")) to listOf(Effect.SaveNote(text.trim()))

private fun askChat(s: UiState, text: String, byVoice: Boolean = false): Pair<UiState, List<Effect>> {
    // A new question: «Новый чат» can no longer be undone, an older question's answer no longer counts.
    val chat = s.chat + ChatMsg(true, text, photo = s.chatPhoto)
    val turn = s.chatTurn + 1
    return s.copy(screen = if (s.voice) s.screen else Screen.Chat, listen = null, chat = chat, chatBusy = true, chatScroll = 0, chatPhoto = null,
        chatByVoice = byVoice, chatTurn = turn, chatUndo = null, chatOffer = null, chatMenu = false) to
        listOf(Effect.Chat(chat.filterNot { it.failed }, turn))
}

/** The voice panel becomes the chat; back from it goes to the screen the question was asked on. */
private fun voiceChat(s: UiState): UiState = s.copy(voice = false, voiceFull = false, screen = Screen.Chat, chatFrom = s.screen, chatMenu = false)

/** The finger moves the voice panel: not while it listens (a release or the wheel ends that). */
fun voicePullable(s: UiState): Boolean = s.voice && s.listen == null && !s.sos && !s.shade

/** The voice goes to the assistant here: the chat itself, or the panel over another screen. */
internal fun talks(s: UiState) = s.screen == Screen.Chat || s.voice

/**
 * The voice panel has the wheel and the button: recording — release asks, the wheel cancels; then the wheel reads
 * the answer, the press opens the chat (or the map the assistant offered), back closes, hold asks again.
 */
private fun onVoice(s: UiState, ev: R1Event): Pair<UiState, List<Effect>> {
    val none = emptyList<Effect>()
    val shut = s.copy(voice = false, listen = null, chatScroll = 0)
    return when (s.listen) {
        is ListenPhase.Recording -> when (ev) {
            R1Event.LongEnd -> s to listOf(Effect.StopListening)
            R1Event.WheelUp, R1Event.WheelDown, R1Event.Double, R1Event.Back ->
                (if (s.chat.size > s.voiceStart) s.copy(listen = null) else shut).copy(flash = t("navigation.cancelled")) to listOf(Effect.CancelListening)
            else -> s to none
        }
        is ListenPhase.Confirm -> when (ev) {
            R1Event.WheelUp, R1Event.WheelDown, R1Event.Double, R1Event.Back -> shut.copy(flash = t("navigation.cancelled")) to listOf(Effect.CancelListening)
            else -> s to none
        }
        null -> when (ev) {
            R1Event.Back -> shut to none
            R1Event.WheelUp -> s.copy(chatScroll = s.chatScroll + 1) to none
            R1Event.WheelDown -> s.copy(chatScroll = s.chatScroll - 1) to none
            R1Event.Press -> when {
                s.toolAsk != null -> s.copy(toolAsk = null) to listOf(Effect.ToolAnswer(true))
                s.chatOffer != null -> reduceStep(s, UiEvent.ChatOpenOffer)
                else -> s.copy(voiceFull = true) to none
            }
            R1Event.LongStart -> startListen(s)
            R1Event.Double -> openCamera(shut)
            else -> s to none
        }
    }
}

/** The recording goes, the chat stays. */
private fun leaveListen(s: UiState, flash: String?): UiState =
    s.copy(listen = null, flash = flash, voice = s.voice && s.chat.size > s.voiceStart) // a panel with nothing asked in it closes

/** Hold the button anywhere (but in Notes): straight into the chat, recording right there. */
/** The MESH conversation open now, if any. */
private fun meshChat(s: UiState): String? =
    if (s.screen == Screen.Device(io.github.sirruf.ember.accessory.AccKind.Mesh)) (s.mesh as? MeshView.Chat)?.key
    else if (s.screen == Screen.Sms && !s.itemMenu) (s.sms as? SmsView.Chat)?.address?.let { "sms:$it" } else null

/**
 * A MESH conversation (canvas «meshChat», «meshSend»): the wheel scrolls back, the button opens the keyboard,
 * hold dictates; the dictated text waits for a press (sent) or the wheel (dropped).
 */
private fun onMeshChat(s: UiState, key: String, ev: R1Event): Pair<UiState, List<Effect>> {
    val none = emptyList<Effect>()
    return when (val l = s.listen) {
        is ListenPhase.Recording -> when (ev) {
            R1Event.LongEnd -> s to listOf(Effect.StopListening)
            R1Event.WheelUp, R1Event.WheelDown, R1Event.Double -> s.copy(listen = null, flash = t("navigation.cancelled")) to listOf(Effect.CancelListening)
            else -> s to none
        }
        is ListenPhase.Confirm -> when (ev) {
            R1Event.Press -> if (l.refine == Refine.Working) s to none else s.copy(listen = null, pageNudge = 0) to listOf(
                if (key.startsWith("sms:")) Effect.SmsSend(key.removePrefix("sms:"), l.text) else Effect.MeshSend(key, l.text))
            R1Event.WheelUp, R1Event.WheelDown, R1Event.Double -> s.copy(listen = null, flash = t("navigation.cancelled")) to none
            else -> s to none
        }
        null -> when (ev) {
            R1Event.LongStart -> s.copy(listen = ListenPhase.Recording(""), shade = false) to listOf(Effect.StartListening)
            R1Event.WheelUp -> s.copy(pageNudge = s.pageNudge + 1) to none
            R1Event.WheelDown -> s.copy(pageNudge = s.pageNudge - 1) to none
            R1Event.Press -> s.copy(pagePress = s.pagePress + 1) to none
            R1Event.Double -> openCamera(s)
            else -> s to none
        }
    }
}

private fun dictateNote(s: UiState): Pair<UiState, List<Effect>> =
    if (s.recBusy) s.copy(flash = t("mic.busy")) to emptyList() else s.copy(listen = ListenPhase.Recording("")) to listOf(Effect.StartListening)

/** Hold: in the chat the question grows in the chat itself; anywhere else the voice panel opens over the screen. */
private fun startListen(s: UiState): Pair<UiState, List<Effect>> = when {
    s.recBusy -> s.copy(flash = t("mic.busy")) to emptyList()
    s.screen == Screen.Chat -> s.copy(listen = ListenPhase.Recording(""), chatScroll = 0, shade = false, chatMenu = false) to listOf(Effect.StartListening)
    else -> s.copy(voice = true, voiceFull = false, voicePlays = false, voiceShown = false, voiceStart = if (s.voice) s.voiceStart else s.chat.size, listen = ListenPhase.Recording(""), chatScroll = 0,
        shade = false, chatMenu = false) to listOf(Effect.StartListening)
}

/** Back one level (swipe left, Esc/Back, «‹ Title»); the screen we return to gets its row back. */
private fun back(s: UiState): Pair<UiState, List<Effect>> {
    val (n, fx) = backStep(s)
    return (if (routeKey(n) != routeKey(s)) n.copy(restoreRoute = routeKey(n)) else n) to fx
}

private fun backStep(s: UiState): Pair<UiState, List<Effect>> {
    val none = emptyList<Effect>()
    return when (val screen = s.screen) {
        // In a group of the home, back goes to the top, onto the group's row.
        Screen.Clock -> s.deckGroup?.let { g -> s.copy(deckGroup = null, deckIndex = DeckId.rows(s.deck, null).indexOf(g).coerceAtLeast(0), deckSeam = 0) to none } ?: (s to none)
        Screen.Chat -> if (s.chatPick) s.copy(chatPick = false) to none else if (s.chatMenu) s.copy(chatMenu = false) to none else s.copy(screen = s.chatFrom ?: Screen.Clock, chatFrom = null, listen = null) to
            if (s.listen is ListenPhase.Recording) listOf(Effect.CancelListening) else none
        Screen.Settings, Screen.Player -> s.copy(screen = Screen.Clock) to none
        Screen.Radio -> s.copy(screen = Screen.Player) to none
        Screen.Alarms -> when {
            s.pageEdit -> s.copy(pageEdit = false) to none
            s.item != null -> s.copy(item = null, itemMenu = false) to none // an alarm's menu is its view
            else -> s.copy(screen = Screen.Clock) to none
        }
        Screen.Focus, is Screen.Game -> s.copy(screen = Screen.Clock) to none
        Screen.Sms -> when {
            s.listen != null -> s.copy(listen = null, flash = t("navigation.cancelled")) to if (s.listen is ListenPhase.Recording) listOf(Effect.CancelListening) else none
            s.itemMenu -> s.copy(itemMenu = false, item = null) to none
            s.sms is SmsView.Contact -> s.copy(sms = SmsView.Contacts, pageIndex = 0) to none
            s.sms is SmsView.Chat || s.sms == SmsView.Contacts -> s.copy(sms = SmsView.Home, pageIndex = 0, pageNudge = 0) to none
            else -> s.copy(screen = Screen.Clock) to none
        }
        is Screen.Call -> s to none // the call screen stays while the call does
        Screen.Map -> s.copy(screen = Screen.Clock) to none
        Screen.Podcasts -> if (s.podBack.isEmpty()) s.copy(screen = Screen.Player) to none else s.copy(pod = s.podBack.last(), podBack = s.podBack.dropLast(1), pageIndex = 0) to none
        Screen.Recorder -> when {
            s.recOpen != null && s.itemMenu -> s.copy(itemMenu = false) to none
            s.recOpen != null -> s.copy(recOpen = null) to none
            else -> s.copy(screen = Screen.Clock) to none
        }
        Screen.Netrunner -> if (s.hunt != null) s.copy(hunt = null) to none else if (s.pageEdit) s.copy(pageEdit = false, pageIndex = 0) to none else s.copy(screen = Screen.Clock) to none
        Screen.Notes -> when (s.listen) {
            is ListenPhase.Recording -> s.copy(listen = null, flash = t("navigation.cancelled")) to listOf(Effect.CancelListening)
            null -> when {
                s.itemMenu -> s.copy(itemMenu = false) to none
                s.item != null -> s.copy(item = null) to none
                else -> s.copy(screen = Screen.Clock) to none
            }
            else -> s.copy(listen = null, flash = t("navigation.cancelled")) to listOf(Effect.CancelListening)
        }
        is Screen.Settings2 -> if (s.pageEdit) s.copy(pageEdit = false) to none else s.copy(screen = screen.from ?: Screen.Settings) to none
        Screen.Welcome -> s to none // the first run ends by «Готово»
        is Screen.Tour -> s.copy(screen = screen.returnTo) to none
        Screen.Photos -> if (s.pageEdit && s.itemMenu) s.copy(itemMenu = false, item = null, pageIndex = s.item?.toIntOrNull() ?: 0) to none else if (s.pageEdit) s.copy(pageEdit = false) to none else s.copy(screen = Screen.Clock) to none
        is Screen.Device -> when {
            s.listen != null -> s.copy(listen = null, flash = t("navigation.cancelled")) to if (s.listen is ListenPhase.Recording) listOf(Effect.CancelListening) else none
            s.pageEdit && screen.kind == io.github.sirruf.ember.accessory.AccKind.Flipper -> s.copy(pageEdit = false, flipAxis = false) to none
            s.flipCards && screen.kind == io.github.sirruf.ember.accessory.AccKind.Flipper -> s.copy(flipCards = false, pageIndex = 0) to none
            s.mesh != MeshView.Home && screen.kind == io.github.sirruf.ember.accessory.AccKind.Mesh -> s.copy(mesh = MeshView.Home, pageIndex = 0, pageNudge = 0) to none
            else -> s.copy(screen = Screen.Clock) to none
        }
        is Screen.Camera -> when {
            s.cameraMenu -> s.copy(cameraMenu = false, cameraThumbSel = false) to none
            s.cameraThumbSel -> s.copy(cameraThumbSel = false) to none
            else -> s.copy(screen = screen.returnTo) to none
        }
        is Screen.Qr -> if (s.itemMenu) s.copy(itemMenu = false) to none else s.copy(screen = screen.returnTo, pageNudge = 0) to none
        is Screen.Portal -> s.copy(screen = screen.returnTo) to none
        is Screen.WebLogin -> s.copy(screen = screen.returnTo) to (if (s.webAsk is WebAsk.Ready) listOf(Effect.Web(screen.base, screen.id, false)) else none)
    }
}

/** A tap on a panel row selects it; on Wi-Fi it also acts. (Dragging a scale sets the level directly, in the VM.) */
private fun shadeAction(s: UiState, row: ShadeRow): Pair<UiState, List<Effect>> =
    if (row == ShadeRow.Sleep) s.copy(shade = false, shadeEdit = false) to listOf(Effect.SleepNow)
    else s.copy(shadeIndex = row.ordinal, shadeEdit = false) to if (row == ShadeRow.Wifi || row == ShadeRow.Offline) listOf(Effect.Shade(row, 0)) else emptyList()

/** The shade's rows in wheel order: the notifications only when there are some. */
fun shadeRows(s: UiState): List<ShadeRow> =
    ShadeRow.entries.filter { it != ShadeRow.Log || s.log.isNotEmpty() }

/**
 * The panel, as every list: the wheel walks the rows, the button acts on one — a scale (brightness, volume) goes
 * under the wheel until the next press (or 4 s alone), Wi-Fi toggles, a notification opens.
 * It opens with the volume under the wheel.
 */
private fun onShade(s: UiState, ev: R1Event): Pair<UiState, List<Effect>> {
    val rows = shadeRows(s)
    val row = ShadeRow.entries.getOrNull(s.shadeIndex)?.takeIf { it in rows } ?: rows[0]
    val none = emptyList<Effect>()
    val scale = row == ShadeRow.Brightness || row == ShadeRow.Volume
    when (ev) {
        R1Event.Back, R1Event.Double -> return s.copy(shade = false, shadeEdit = false) to none
        R1Event.LongStart -> return onHw(s.copy(shade = false, shadeEdit = false), ev)
        else -> Unit
    }
    if (s.shadeEdit && scale) return when (ev) {
        R1Event.WheelUp -> s to listOf(Effect.Shade(row, +1))
        R1Event.WheelDown -> s to listOf(Effect.Shade(row, -1))
        R1Event.Press -> s.copy(shadeEdit = false) to none
        else -> s to none
    }
    val i = rows.indexOf(row)
    fun go(to: Int): UiState {
        val r = rows[to.coerceIn(0, rows.size - 1)]
        return s.copy(shadeIndex = r.ordinal, shadeEdit = false, logIndex = if (r == ShadeRow.Log) (if (to < i) s.log.size - 1 else 0) else s.logIndex)
    }
    return when (ev) {
        R1Event.WheelUp -> if (row == ShadeRow.Log && s.logIndex > 0) s.copy(logIndex = s.logIndex - 1) to none else go(i - 1) to none
        R1Event.WheelDown -> if (row == ShadeRow.Log && s.logIndex < s.log.size - 1) s.copy(logIndex = s.logIndex + 1) to none else go(i + 1) to none
        R1Event.Press -> when (row) {
            ShadeRow.Brightness, ShadeRow.Volume -> s.copy(shadeEdit = true) to none
            ShadeRow.Wifi, ShadeRow.Offline -> s to listOf(Effect.Shade(row, 0))
            // «Погасить экран»: for the pocket; the shade closes.
            ShadeRow.Sleep -> s.copy(shade = false, shadeEdit = false) to listOf(Effect.SleepNow)
            ShadeRow.Log -> openLog(s)
        }
        else -> s to none
    }
}

const val LOG_MAX = 20

/** The selected notification: a MESH one opens its chat (if MESH opens now); others take the panel back to its top. */
private fun openLog(s: UiState): Pair<UiState, List<Effect>> {
    val key = s.log.getOrNull(s.logIndex)?.mesh ?: return s to emptyList()
    if (key.startsWith("sms:")) return reduce(s, UiEvent.SmsOpen(SmsView.Chat(key.removePrefix("sms:"))))
    if (s.meshBlock != null) return s.copy(flash = s.meshBlock) to emptyList()
    return s.copy(shade = false, screen = Screen.Device(io.github.sirruf.ember.accessory.AccKind.Mesh), mesh = MeshView.Chat(key),
        pageIndex = 0, pageNudge = 0, pageEdit = false, listen = null) to emptyList()
}

/** The camera keeps the screen on; this long with no key or touch it closes (2026-12-23: 25 min in a pocket took 10%). */
const val CAMERA_IDLE_MS = 120_000L

private fun openCamera(s: UiState): Pair<UiState, List<Effect>> =
    s.copy(screen = Screen.Camera(s.screen), cameraQr = null, cameraQrArmed = false, cameraThumb = false, cameraThumbSel = false, cameraMenu = false,
        cameraHold = false) to emptyList()

/** Hold the button in the camera: the shot goes to the assistant with this. */
fun TRANSLATE_PROMPT() = t("navigation.translate_all_the_text")

/**
 * A QR from the camera: Wi-Fi and channel links act at once; pairing and an event's reminder ask a second press;
 * a place opens the map, a contact goes to the notes; a link or a text opens «Что в QR» (nothing goes out by itself).
 */
private fun onQr(s: UiState, raw: String): Pair<UiState, List<Effect>> {
    val Q = io.github.sirruf.ember.qr.QrAction
    val done = s.copy(cameraQr = null, cameraQrArmed = false)
    return when (val a = Q.of(raw)) {
        is io.github.sirruf.ember.qr.QrAction.Wifi, is io.github.sirruf.ember.qr.QrAction.MeshChannels -> done to listOf(Effect.Qr(a))
        is io.github.sirruf.ember.qr.QrAction.Pair, is io.github.sirruf.ember.qr.QrAction.Event ->
            if (!s.cameraQrArmed) s.copy(cameraQrArmed = true) to emptyList()
            else if (a is io.github.sirruf.ember.qr.QrAction.Pair) done.copy(screen = Screen.Settings2(SettingsPage.Server), pageIndex = 0) to listOf(Effect.Qr(a))
            else done to listOf(Effect.Qr(a))
        is io.github.sirruf.ember.qr.QrAction.WebLogin -> reduce(done, UiEvent.OpenWebLogin(a.base, a.id))
        is io.github.sirruf.ember.qr.QrAction.Place -> done.copy(screen = Screen.Map, mapPins = listOf(io.github.sirruf.ember.ui.MapPin(a.lat, a.lon, a.label)), mapRoute = null, pageNudge = 0) to emptyList()
        is io.github.sirruf.ember.qr.QrAction.Contact -> if (a.phone.isNotBlank()) done.copy(flash = t("qr.contact.saved")) to listOf(Effect.SaveContact(a.raw))
            else done.copy(flash = t("qr.contact.noted")) to listOf(Effect.SaveNote(a.name))
        is io.github.sirruf.ember.qr.QrAction.Link, is io.github.sirruf.ember.qr.QrAction.Text -> done.copy(screen = Screen.Qr(raw, s.screen), itemMenu = false, pageIndex = 0, pageNudge = 0) to emptyList()
    }
}

/** One step of the tour: its gesture moves on (and does nothing else); «Колесо» takes either way, «Выше первой» the wheel up. */
private fun tour(s: UiState, sc: Screen.Tour, ev: R1Event): Pair<UiState, List<Effect>> {
    val ok = when (sc.step) {
        TourStep.Wheel -> ev == R1Event.WheelUp || ev == R1Event.WheelDown
        TourStep.Top -> ev == R1Event.WheelUp
        else -> ev == sc.step.waits
    }
    if (!ok) return s to emptyList()
    val next = TourStep.entries.getOrNull(sc.step.ordinal + 1)
    return if (next == null) s.copy(screen = sc.returnTo) to emptyList()
    else s.copy(screen = sc.copy(step = next)) to emptyList()
}

/**
 * The deck is a ring with a seam: at an end the first click stays (the edge sound says where you are, blind), the next
 * one in the same direction goes to the other end. The view model drops a click that comes too fast after the stop, so a
 * fast spin does not run over the seam.
 */
private fun ring(s: UiState, d: Int): UiState {
    val last = (s.home.size - 1).coerceAtLeast(0)
    val i = s.deckIndex + d
    return when {
        i in 0..last -> s.copy(deckIndex = i, deckSeam = 0)
        s.deckSeam == d -> s.copy(deckIndex = if (d > 0) 0 else last, deckSeam = 0)
        else -> s.copy(deckSeam = d)
    }
}

/** The deck changed (an accessory, the player, a missed alarm): the selection stays on its row. */
private fun redeck(s: UiState, items: List<DeckId>): UiState {
    val at = s.home.getOrNull(s.deckIndex)
    // A group that lost all its rows (an accessory went) closes.
    val group = s.deckGroup?.takeIf { DeckId.rows(items, it).isNotEmpty() }
    val rows = DeckId.rows(items, group)
    val keep = rows.indexOf(at).takeIf { it >= 0 } ?: (if (group != s.deckGroup) rows.indexOf(s.deckGroup).takeIf { it >= 0 } else null)
        ?: s.deckIndex.coerceIn(0, (rows.size - 1).coerceAtLeast(0))
    return s.copy(deck = items, deckGroup = group, deckIndex = keep, deckSeam = 0)
}

private fun onHw(s: UiState, ev: R1Event): Pair<UiState, List<Effect>> {
    val none = emptyList<Effect>()
    val lastSettings = SettingsPage.listed.size - 1
    return when (val screen = s.screen) {
        Screen.Clock -> when (ev) {
            // The deck is the home: the wheel picks a row, the button opens it.
            R1Event.Press -> s.home.getOrNull(s.deckIndex)?.let { openDeck(s.copy(deckSeam = 0), it) } ?: (s.copy(deckSeam = 0) to none)
            R1Event.WheelUp -> ring(s, -1) to none
            R1Event.WheelDown -> ring(s, +1) to none
            R1Event.LongStart -> startListen(s)
            R1Event.Double -> openCamera(s)
            else -> s to none
        }
        Screen.Settings -> when (ev) {
            R1Event.WheelUp -> s.copy(settingsIndex = (s.settingsIndex - 1).coerceAtLeast(-1)) to none
            R1Event.WheelDown -> s.copy(settingsIndex = (s.settingsIndex + 1).coerceAtMost(lastSettings)) to none
            R1Event.Press -> if (s.settingsIndex < 0) back(s.copy(settingsIndex = 0))
                else s.copy(pageIndex = 0, pageEdit = false, screen = Screen.Settings2(SettingsPage.listed[s.settingsIndex])) to none
            R1Event.LongStart -> startListen(s)
            R1Event.Double -> openCamera(s)
            else -> s to none
        }
        is Screen.Device -> if (s.pageEdit && screen.kind == io.github.sirruf.ember.accessory.AccKind.Flipper) flipperRemote(s, ev)
        else if (meshChat(s) != null) onMeshChat(s, meshChat(s)!!, ev) else when (ev) {
            R1Event.Double -> openCamera(s)
            R1Event.LongStart -> startListen(s)
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.Press -> listPress(s)
            else -> s to none
        }
        Screen.Welcome -> when (ev) {
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.Press -> listPress(s)
            else -> s to none // no camera, no voice before the device is set up
        }
        is Screen.Tour -> tour(s, screen, ev)
        is Screen.Settings2 -> if (s.pageEdit) when (ev) {
            R1Event.WheelUp -> s.copy(pageNudge = s.pageNudge + 1) to none
            R1Event.WheelDown -> s.copy(pageNudge = s.pageNudge - 1) to none
            R1Event.Press -> s.copy(pageEdit = false) to none
            R1Event.LongStart -> startListen(s.copy(pageEdit = false))
            else -> s to none
        } else when (ev) {
            R1Event.Double -> openCamera(s)
            R1Event.LongStart -> startListen(s)
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.Press -> listPress(s)
            else -> s to none
        }
        Screen.Notes -> when (s.listen) {
            is ListenPhase.Recording -> when (ev) {
                R1Event.LongEnd -> s to listOf(Effect.StopListening)
                R1Event.WheelUp, R1Event.WheelDown, R1Event.Double -> s.copy(listen = null, flash = t("navigation.cancelled")) to listOf(Effect.CancelListening)
                else -> s to none
            }
            // In an open note the hold asks the assistant (about it: «удали эту», «переведи»), as in a recording.
            null -> if (s.item != null && s.itemMenu) menuHw(s, ev) else if (s.item != null) viewHw(s, ev) { startListen(s) } else when (ev) {
                // In the list the button writes: hold and say the note.
                R1Event.LongStart -> dictateNote(s)
                R1Event.Double -> openCamera(s)
                R1Event.WheelUp -> listWheel(s, -1) to none
                R1Event.WheelDown -> listWheel(s, +1) to none
                R1Event.Press -> listPress(s)
                else -> s to none
            }
            else -> s to none // the server is cleaning the dictation: a moment
        }
        Screen.Photos -> if (s.pageEdit && s.itemMenu) menuHw(s, ev, editing = false)
        else if (s.pageEdit) when (ev) {
            // One photo open: the wheel goes to the next / previous photo, the button to its menu.
            R1Event.WheelUp -> s.copy(pageNudge = s.pageNudge - 1) to none
            R1Event.WheelDown -> s.copy(pageNudge = s.pageNudge + 1) to none
            // The photo's index waits in [UiState.item] while the menu has the wheel.
            R1Event.Press -> s.copy(itemMenu = true, item = s.pageIndex.toString(), pageIndex = 0) to none
            R1Event.Double -> openCamera(s.copy(pageEdit = false))
            R1Event.LongStart -> startListen(s.copy(pageEdit = false))
            else -> s to none
        } else when (ev) {
            R1Event.Double -> openCamera(s)
            R1Event.LongStart -> startListen(s)
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.Press -> listPress(s)
            else -> s to none
        }
        // The list: the wheel picks, the button starts the hunt (the screen knows the id); hunting: the button stops it.
        // The list: the wheel picks, the button records / stops / opens (the screen decides); a transcript: the wheel reads.
        Screen.Podcasts -> when (ev) {
            R1Event.Press -> listPress(s)
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.LongStart -> startListen(s)
            R1Event.Double -> openCamera(s)
            else -> s to none
        }
        // The screen knows what the button and the wheel mean now (start / pause / minutes / reset).
        Screen.Map -> when (ev) {
            R1Event.Press -> s.copy(pagePress = s.pagePress + 1) to none
            R1Event.WheelUp -> s.copy(pageNudge = s.pageNudge + 1) to none
            R1Event.WheelDown -> s.copy(pageNudge = s.pageNudge - 1) to none
            R1Event.LongStart -> startListen(s)
            R1Event.Double -> openCamera(s)
            else -> s to none
        }
        // A conversation: the wheel reads back, the press opens its menu (написать, позвонить, удалить), hold dictates.
        Screen.Sms -> if (s.itemMenu) menuHw(s, ev, editing = false)
            else if (meshChat(s) != null && s.listen == null && ev == R1Event.Press) s.copy(itemMenu = true, pageIndex = 0) to none
            else if (meshChat(s) != null) onMeshChat(s, meshChat(s)!!, ev) else when (ev) {
                R1Event.Double -> openCamera(s)
                R1Event.LongStart -> startListen(s)
                R1Event.WheelUp -> listWheel(s, -1) to none
                R1Event.WheelDown -> listWheel(s, +1) to none
                R1Event.Press -> listPress(s)
                else -> s to none
            }
        // A call: the wheel picks (ответить / отклонить, завершить, микрофон, громкость), the press does it; nothing else.
        is Screen.Call -> when (ev) {
            R1Event.WheelUp -> listWheel(s, -1).copy(pageIndex = (s.pageIndex - 1).coerceAtLeast(0)) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.Press -> if (s.pageIndex < 0) s.copy(pageIndex = 0) to none else listPress(s)
            else -> s to none
        }
        // A game has the wheel and the press; hold is the voice, as everywhere. No camera: two quick presses are two presses.
        is Screen.Game -> when (ev) {
            R1Event.Press -> s.copy(pagePress = s.pagePress + 1) to none
            R1Event.WheelUp -> s.copy(pageNudge = s.pageNudge + 1) to none
            R1Event.WheelDown -> s.copy(pageNudge = s.pageNudge - 1) to none
            R1Event.LongStart -> startListen(s)
            else -> s to none
        }
        Screen.Focus -> when (ev) {
            R1Event.Press -> s.copy(pagePress = s.pagePress + 1) to none
            R1Event.WheelUp -> s.copy(pageNudge = s.pageNudge + 1) to none
            R1Event.WheelDown -> s.copy(pageNudge = s.pageNudge - 1) to none
            R1Event.LongStart -> startListen(s)
            R1Event.Double -> openCamera(s)
            else -> s to none
        }
        // The list: the wheel picks, the button records / stops / opens; a transcript: the wheel reads, the press opens its menu.
        // Hold is the voice, as everywhere (while the dictaphone records, it says the microphone is busy).
        Screen.Recorder -> if (s.recOpen != null && s.itemMenu) menuHw(s, ev)
        else if (s.recOpen != null) viewHw(s, ev) { startListen(s) }
        else when (ev) {
            R1Event.Press -> listPress(s)
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.LongStart -> startListen(s)
            R1Event.Double -> openCamera(s)
            else -> s to none
        }
        // «Эфир» (pageEdit): a menu — the wheel walks the rows, the press runs one.
        Screen.Netrunner -> if (s.pageEdit) when (ev) {
            R1Event.Press -> listPress(s)
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.LongStart -> startListen(s)
            R1Event.Double -> openCamera(s)
            else -> s to none
        } else when (ev) {
            R1Event.Press -> if (s.hunt != null) s.copy(hunt = null) to none else s.copy(pagePress = s.pagePress + 1) to none
            R1Event.WheelUp -> if (s.hunt != null) s to none else s.copy(pageNudge = s.pageNudge + 1) to none
            R1Event.WheelDown -> if (s.hunt != null) s to none else s.copy(pageNudge = s.pageNudge - 1) to none
            R1Event.LongStart -> startListen(s)
            R1Event.Double -> openCamera(s)
            else -> s to none
        }
        Screen.Alarms -> if (s.item != null) menuHw(s, ev) else when (ev) {
            R1Event.Double -> openCamera(s)
            R1Event.LongStart -> startListen(s)
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.Press -> listPress(s)
            else -> s to none
        }
        Screen.Radio, Screen.Player -> when (ev) {
            R1Event.Double -> openCamera(s)
            R1Event.LongStart -> startListen(s)
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.Press -> listPress(s)
            else -> s to none
        }
        Screen.Chat -> if (s.listen is ListenPhase.Recording) when (ev) {
            R1Event.LongEnd -> s to listOf(Effect.StopListening)
            R1Event.WheelUp, R1Event.WheelDown, R1Event.Double -> leaveListen(s, t("navigation.cancelled")) to listOf(Effect.CancelListening)
            else -> s to none
        } else if (s.listen != null) when (ev) { // the server is cleaning the draft: a moment
            R1Event.WheelUp, R1Event.WheelDown, R1Event.Double -> leaveListen(s, t("navigation.cancelled")) to none
            else -> s to none
        } else if (s.chatPick) when (ev) {
            // «Убрать вопрос»: the wheel picks a question, the press asks, the second press removes it.
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.Press -> listPress(s)
            R1Event.LongStart -> startListen(s.copy(chatPick = false))
            R1Event.Double -> openCamera(s.copy(chatPick = false))
            else -> s to none
        } else if (s.chatMenu) when (ev) {
            // The chat's menu: the wheel picks, the press runs (a «⊘ Новый чат» asks again first).
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.Press -> listPress(s)
            R1Event.LongStart -> startListen(s.copy(chatMenu = false))
            R1Event.Double -> openCamera(s.copy(chatMenu = false))
            else -> s to none
        } else when (ev) {
            R1Event.LongStart -> startListen(s)
            // A wheel step: the screen moves the text a third of its height (ChatScreen reads the change).
            R1Event.WheelUp -> s.copy(chatScroll = s.chatScroll + 1) to none
            R1Event.WheelDown -> s.copy(chatScroll = s.chatScroll - 1) to none
            R1Event.Press -> when {
                // The assistant's «delete …?»: the press is the yes.
                s.toolAsk != null -> s.copy(toolAsk = null) to listOf(Effect.ToolAnswer(true))
                // «Чат очищен · нажми — вернуть».
                s.chatUndo != null -> s.copy(chat = s.chatUndo.chat, chatSummary = s.chatUndo.summary, chatUndo = null, flash = t("chat.restored")) to none
                s.chatPhoto != null && !s.chatBusy -> askChat(s, t("common.whats_in_the_photo"))
                // A press never wipes anything: it opens the chat's menu.
                else -> s.copy(chatMenu = true, pageIndex = 0) to none
            }
            R1Event.Double -> openCamera(s)
            else -> s to none
        }
        is Screen.WebLogin -> if (ev != R1Event.Press) s to none else when (s.webAsk) {
            is WebAsk.Ready -> s.copy(webAsk = WebAsk.Sending) to listOf(Effect.Web(screen.base, screen.id, true))
            is WebAsk.Failed -> s.copy(screen = screen.returnTo) to none
            else -> s to none
        }
        is Screen.Portal -> when (ev) {
            R1Event.WheelUp -> s.copy(portalWheel = s.portalWheel - 1) to none
            R1Event.WheelDown -> s.copy(portalWheel = s.portalWheel + 1) to none
            else -> s to none // the page is typed into and tapped; the button would only get in the way
        }
        is Screen.Camera -> if (s.cameraMenu) when (ev) {
            // The shot's menu: translate, ask, delete (a second press).
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.Press -> listPress(s)
            R1Event.Double -> s.copy(screen = screen.returnTo, cameraMenu = false) to none
            else -> s to none
        } else when (ev) {
            R1Event.Double -> s.copy(screen = screen.returnTo) to none
            R1Event.Press -> when {
                s.cameraQr != null -> onQr(s, s.cameraQr)
                s.cameraThumbSel -> s.copy(cameraMenu = true, pageIndex = 0) to none
                // The press always shoots.
                else -> s.copy(cameraShots = s.cameraShots + 1, cameraThumb = false, cameraThumbSel = false) to none
            }
            R1Event.WheelUp, R1Event.WheelDown -> when {
                s.cameraQr != null -> s.copy(cameraQr = null, cameraQrArmed = false) to none
                // For 3 s after a shot the wheel picks its thumbnail (and lets it go again).
                s.cameraThumb -> s.copy(cameraThumbSel = !s.cameraThumbSel) to none
                else -> s.copy(cameraFront = !s.cameraFront) to none
            }
            // Hold: the frame freezes and the question about it is said over it.
            R1Event.LongStart -> startListen(s.copy(cameraShots = s.cameraShots + 1, cameraHold = true, cameraQr = null, cameraThumb = false, cameraThumbSel = false))
            else -> s to none
        }
        is Screen.Qr -> if (screen.raw == null) when (ev) {
            R1Event.WheelUp -> listWheel(s, -1) to none
            R1Event.WheelDown -> listWheel(s, +1) to none
            R1Event.Press -> listPress(s)
            R1Event.LongStart -> startListen(s)
            R1Event.Double -> openCamera(s)
            else -> s to none
        } else if (s.itemMenu) menuHw(s, ev) else viewHw(s, ev) { startListen(s) }
    }
}


/** The podcast screen's views. */
sealed interface PodView {
    data object Home : PodView
    data object Found : PodView
    data object Genres : PodView
    data class Open(val show: io.github.sirruf.ember.podcast.Show) : PodView
}

/**
 * The Flipper's own buttons from the R1: wheel ↑↓ (←→ after a hold), press OK, double press BACK on the Flipper.
 * Back on the R1 (Esc, swipe) leaves the remote.
 */
private fun flipperRemote(s: UiState, ev: R1Event): Pair<UiState, List<Effect>> {
    return when (ev) {
        R1Event.WheelUp -> s to listOf(Effect.Flipper(if (s.flipAxis) K.LEFT else K.UP))
        R1Event.WheelDown -> s to listOf(Effect.Flipper(if (s.flipAxis) K.RIGHT else K.DOWN))
        R1Event.Press -> s to listOf(Effect.Flipper(K.OK))
        R1Event.Double -> s to listOf(Effect.Flipper(K.BACK))
        R1Event.LongStart -> s.copy(flipAxis = !s.flipAxis) to emptyList()
        else -> s to emptyList()
    }
}

/**
 * The iPod's wheel: in a long list of «Плеер» a spin that goes on ([streak] clicks one after another, no pause) moves
 * several rows a click. Short lists and single clicks always go row by row.
 */
fun wheelRows(s: UiState, streak: Int): Int = when {
    s.screen != Screen.Podcasts && s.screen != Screen.Radio && s.screen != Screen.Player -> 1
    s.shade || s.voice || s.player != SheetAt.Closed || s.pageRows < 15 -> 1
    streak >= 16 && s.pageRows >= 60 -> 6
    streak >= 8 -> 3
    else -> 1
}
