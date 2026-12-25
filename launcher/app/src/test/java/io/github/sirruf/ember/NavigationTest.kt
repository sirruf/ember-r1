package io.github.sirruf.ember

import io.github.sirruf.ember.app.DeckId
import io.github.sirruf.ember.app.ShadeRow
import io.github.sirruf.ember.app.Effect
import io.github.sirruf.ember.app.ListenPhase
import io.github.sirruf.ember.app.Refine
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.SettingsPage
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.app.UiState
import io.github.sirruf.ember.app.WebAsk
import io.github.sirruf.ember.app.reduce
import io.github.sirruf.ember.input.R1Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class NavigationTest {
    private val start = UiState()

    private fun UiState.go(vararg evs: UiEvent): Pair<UiState, List<Effect>> {
        var s = this
        var fx = emptyList<Effect>()
        for (e in evs) { val r = reduce(s, e); s = r.first; fx = r.second }
        return s to fx
    }
    private fun hw(e: R1Event) = UiEvent.Hw(e)

    @Test fun `clock opens the deck row by press, double opens the camera, swipe up does nothing`() {
        assertEquals(Screen.Chat, start.go(hw(R1Event.Press)).first.screen)
        assertEquals(start, start.go(UiEvent.SwipeUp).first)
        assertEquals(Screen.Camera(Screen.Clock), start.go(hw(R1Event.Double)).first.screen)
        assertEquals(Screen.Clock, start.go(hw(R1Event.Double), hw(R1Event.Double)).first.screen)
    }

    @Test fun `camera - press shoots, wheel flips, back closes`() {
        val (cam, _) = start.copy(screen = Screen.Radio).go(hw(R1Event.Double), hw(R1Event.Press), hw(R1Event.WheelUp))
        assertEquals(1, cam.cameraShots)
        assertEquals(true, cam.cameraFront)
        assertEquals(Screen.Radio, cam.go(UiEvent.SwipeBack).first.screen)
    }

    @Test fun `swipe down opens the panel with the volume under the wheel - then the wheel walks rows, press acts`() {
        val (shade, _) = start.go(UiEvent.SwipeDown)
        assertEquals(true, shade.shade); assertEquals(ShadeRow.Volume.ordinal, shade.shadeIndex); assertEquals(true, shade.shadeEdit)
        assertEquals(listOf<Effect>(Effect.Shade(ShadeRow.Volume, +1)), shade.go(hw(R1Event.WheelUp)).second)
        assertEquals(listOf<Effect>(Effect.Shade(ShadeRow.Volume, -1)), shade.go(hw(R1Event.WheelDown)).second)
        // press lets the scale go: the wheel walks the rows and never changes a value or Wi-Fi
        val rows = shade.go(hw(R1Event.Press)).first
        assertEquals(false, rows.shadeEdit)
        val (wifi, fx) = rows.go(hw(R1Event.WheelDown))
        assertEquals(ShadeRow.Wifi.ordinal, wifi.shadeIndex); assertTrue(fx.isEmpty())
        val net = wifi.go(hw(R1Event.WheelDown)).first
        assertEquals(ShadeRow.Offline.ordinal, net.shadeIndex)
        assertEquals(listOf<Effect>(Effect.Shade(ShadeRow.Offline, 0)), net.go(hw(R1Event.Press)).second)
        assertEquals(listOf<Effect>(Effect.Shade(ShadeRow.Offline, 0)), shade.go(UiEvent.TapShade(ShadeRow.Offline)).second)
        // what comes back: as it was; from «both off» — Wi-Fi, so the switch always does something
        assertEquals(listOf(true to true, true to false, false to true, true to false), listOf(true to true, true to false, false to true, false to false)
            .map { (w, d) -> io.github.sirruf.ember.admin.Offline.back(w, d) })
        assertEquals(ShadeRow.Sleep.ordinal, net.go(hw(R1Event.WheelDown)).first.shadeIndex) // no player, no log: «Погасить экран» is the end
        assertEquals(ShadeRow.Sleep.ordinal, net.go(hw(R1Event.WheelDown), hw(R1Event.WheelDown)).first.shadeIndex)
        assertEquals(listOf<Effect>(Effect.Shade(ShadeRow.Wifi, 0)), wifi.go(hw(R1Event.Press)).second)
        val bright = rows.go(hw(R1Event.WheelUp)).first
        assertEquals(ShadeRow.Brightness.ordinal, bright.shadeIndex)
        assertEquals(listOf<Effect>(Effect.Shade(ShadeRow.Brightness, +1)), bright.go(hw(R1Event.Press), hw(R1Event.WheelUp)).second)
        assertEquals(false, shade.go(UiEvent.ShadeEditOff).first.shadeEdit)
        // touch: a tap selects; on Wi-Fi it toggles
        assertEquals(listOf<Effect>(Effect.Shade(ShadeRow.Wifi, 0)), shade.go(UiEvent.TapShade(ShadeRow.Wifi)).second)
        assertEquals(false, shade.go(UiEvent.SwipeUp).first.shade)
        assertEquals(Screen.Clock, shade.go(UiEvent.SwipeBack).first.screen)
        assertEquals(false, shade.go(hw(R1Event.Double)).first.shade)
    }

    @Test fun `no shade while the voice records - it would swallow the release`() {
        val rec = start.copy(screen = Screen.Chat, listen = ListenPhase.Recording("а"))
        assertEquals(false, rec.go(UiEvent.SwipeDown).first.shade)
    }

    @Test fun `wheel moves the selection and stops at the ends`() {
        val (s, _) = start.copy(screen = Screen.Settings).go(hw(R1Event.WheelDown), hw(R1Event.WheelDown), hw(R1Event.WheelDown))
        assertEquals(3, s.settingsIndex)
        assertEquals(-1, s.go(hw(R1Event.WheelUp), hw(R1Event.WheelUp), hw(R1Event.WheelUp), hw(R1Event.WheelUp), hw(R1Event.WheelUp)).first.settingsIndex) // the header, then the edge
        val last = SettingsPage.listed.size - 1
        assertEquals(last, start.copy(screen = Screen.Settings, settingsIndex = last).go(hw(R1Event.WheelDown)).first.settingsIndex)
    }

    @Test fun `wheel while recording cancels and nothing is sent`() {
        val (s, fx) = start.go(hw(R1Event.LongStart), hw(R1Event.WheelUp))
        assertEquals(listOf(Effect.CancelListening), fx)
        assertEquals(Screen.Clock, s.screen) // the voice panel was over the home; it closes, the home stays
        assertEquals(false, s.voice)
        assertNull(s.listen)
    }

    @Test fun `back in confirm drops the text`() {
        val (s, fx) = start.go(hw(R1Event.LongStart), hw(R1Event.LongEnd), UiEvent.SpeechFinal("x", refining = true), UiEvent.SwipeBack)
        assertEquals(listOf<Effect>(Effect.CancelListening), fx) // the server's clean pass is dropped too
        assertEquals(Screen.Clock, s.screen); assertEquals(false, s.voice); assertTrue(s.chat.isEmpty())
    }

    @Test fun `hold opens the voice panel over the screen, swipe back cancels`() {
        val (rec, fx) = start.go(hw(R1Event.LongStart))
        assertEquals(Screen.Clock, rec.screen); assertEquals(true, rec.voice)
        assertEquals(ListenPhase.Recording(""), rec.listen)
        assertEquals(listOf<Effect>(Effect.StartListening), fx)
        val (gone, fx2) = rec.go(UiEvent.SwipeBack)
        assertEquals(Screen.Clock, gone.screen); assertEquals(false, gone.voice)
        assertEquals(listOf<Effect>(Effect.CancelListening), fx2)
        // in the chat itself the question grows in the chat: no panel
        val inChat = start.copy(screen = Screen.Chat).go(hw(R1Event.LongStart)).first
        assertEquals(false, inChat.voice); assertEquals(ListenPhase.Recording(""), inChat.listen)
    }

    @Test fun `photo from the chat goes with the next question, typed text is sent`() {
        val chat = start.copy(screen = Screen.Chat)
        val (cam, _) = chat.go(UiEvent.ChatCamera)
        assertEquals(Screen.Camera(Screen.Chat), cam.screen)
        val (back, _) = cam.go(UiEvent.PhotoTaken("/p/1.jpg"))
        assertEquals(Screen.Chat, back.screen)
        assertEquals("/p/1.jpg", back.chatPhoto)
        val (sent, fx) = back.go(hw(R1Event.Press)) // the button asks about the photo
        assertEquals("/p/1.jpg", sent.chat.last().photo)
        assertNull(sent.chatPhoto)
        assertEquals(1, fx.size)
        val (typed, fx2) = sent.go(UiEvent.ChatReply("кот"), UiEvent.ChatText("  а какого цвета? "))
        assertEquals("а какого цвета?", typed.chat.last().text)
        assertEquals(3, (fx2.single() as Effect.Chat).history.size)
    }

    @Test fun `compaction replaces the old part with a note and keeps the summary, a new chat clears it`() {
        val msgs = (1..20).flatMap { listOf(io.github.sirruf.ember.app.ChatMsg(true, "q$it"), io.github.sirruf.ember.app.ChatMsg(false, "a$it")) }
        val s = UiState(screen = Screen.Chat, chat = msgs)
        val (c, _) = s.go(UiEvent.ChatCompacted(30, msgs.first(), "раньше: …", "[memory] сжато"))
        assertEquals(11, c.chat.size)
        assertEquals("[memory] сжато", c.chat.first().text)
        assertEquals("q16", c.chat[1].text)
        assertEquals("раньше: …", c.chatSummary)
        // a late result for a chat that already changed does nothing
        assertEquals(c, c.go(UiEvent.ChatCompacted(5, msgs.first(), "x", "y")).first)
        assertNull(c.go(UiEvent.ChatClear).first.chatSummary)
    }

    @Test fun `answers to spoken questions are read aloud, typed ones are not`() {
        val (asked, _) = start.go(hw(R1Event.LongStart), hw(R1Event.LongEnd), UiEvent.SpeechFinal("который час"))
        assertEquals(true, asked.chatByVoice)
        val (_, fx) = asked.go(UiEvent.ChatReply("Девять утра."))
        assertEquals(listOf<Effect>(Effect.Speak("Девять утра.")), fx)
        val (typed, _) = asked.go(UiEvent.ChatReply("x"), UiEvent.ChatText("а завтра?"))
        assertEquals(emptyList<Effect>(), typed.go(UiEvent.ChatReply("Суббота.")).second)
    }

    @Test fun `empty recognition returns without a confirm`() {
        val (s, _) = start.go(hw(R1Event.LongStart), hw(R1Event.LongEnd), UiEvent.SpeechFinal("  "))
        assertEquals(Screen.Clock, s.screen); assertEquals(false, s.voice)
        assertNull(s.listen)
        assertEquals(true, s.chat.isEmpty())
    }

    @Test fun `settings pages open by wheel and press, back returns`() {
        val (page, _) = start.copy(screen = Screen.Settings).go(hw(R1Event.WheelDown), hw(R1Event.Press))
        assertEquals(Screen.Settings2(SettingsPage.Bluetooth), page.screen) // Wi-Fi first, then Bluetooth and devices
        assertEquals(Screen.Settings, page.go(hw(R1Event.Back)).first.screen)
        assertEquals(Screen.Settings, page.go(UiEvent.SwipeBack).first.screen)
    }

    @Test fun `hold asks the chat, the answer lands in it`() {
        val (asked, fx) = start.go(hw(R1Event.LongStart), hw(R1Event.LongEnd), UiEvent.SpeechFinal("какое число"))
        assertEquals(Screen.Clock, asked.screen); assertEquals(true, asked.voice) // asked in the panel, over the home
        assertEquals(true, asked.chatBusy)
        assertEquals(listOf<Effect>(Effect.Chat(listOf(io.github.sirruf.ember.app.ChatMsg(true, "какое число")), 1)), fx)
        val (answered, _) = asked.go(UiEvent.ChatReply("18 декабря"))
        assertEquals(listOf("какое число", "18 декабря"), answered.chat.map { it.text })
        // the next question carries the history; the server-cleaned text replaces the draft
        val (next, fx2) = answered.go(hw(R1Event.LongStart), hw(R1Event.LongEnd), UiEvent.SpeechFinal("а завтра", refining = true), UiEvent.SpeechRefined("А завтра?"))
        assertEquals(Screen.Clock, next.screen); assertEquals(true, next.voice)
        assertEquals(3, (fx2.single() as Effect.Chat).history.size)
        // the press opens the chat; back from it returns to the home
        val opened = next.go(UiEvent.ChatReply("19-е", turn = next.chatTurn), hw(R1Event.Press), UiEvent.VoiceLanded).first
        assertEquals(Screen.Chat, opened.screen); assertEquals(false, opened.voice)
        assertEquals(Screen.Clock, opened.go(hw(R1Event.Back)).first.screen)
        assertEquals("А завтра?", next.chat.last().text)
    }

    @Test fun `server refine in the chat - the clean text is asked, a failure asks the draft`() {
        val s = start.go(hw(R1Event.LongStart), hw(R1Event.LongEnd), UiEvent.SpeechFinal("какое число", refining = true)).first
        assertEquals(ListenPhase.Confirm("какое число", Refine.Working), s.listen)
        assertEquals("Какое число?", s.go(UiEvent.SpeechRefined("Какое число?")).first.chat.last().text)
        val failed = s.go(UiEvent.SpeechRefined(null)).first
        assertEquals("какое число", failed.chat.last().text)
        assertNull(failed.listen)
        // a late answer after the question went changes nothing
        assertEquals(failed, failed.go(UiEvent.SpeechRefined("other")).first)
    }

    @Test fun `a recognition failure in the chat ends the recording`() {
        val (s, _) = start.go(hw(R1Event.LongStart), UiEvent.SpeechFailed("no model"))
        assertEquals(Screen.Clock, s.screen); assertEquals(false, s.voice)
        assertNull(s.listen)
        assertEquals("Не распознано", s.flash)
    }

    @Test fun `a slider takes the wheel after the button and gives it back`() {
        val page = start.copy(screen = Screen.Settings2(io.github.sirruf.ember.app.SettingsPage.Sound), pageRows = 4, pageIndex = 1)
        val edit = page.go(UiEvent.PageEdit(true), hw(R1Event.WheelUp), hw(R1Event.WheelUp), hw(R1Event.WheelDown)).first
        assertEquals(1, edit.pageNudge); assertEquals(1, edit.pageIndex); assertEquals(true, edit.pageEdit)
        assertEquals(false, edit.go(hw(R1Event.Press)).first.pageEdit)
        // back leaves the slider first, then the page
        val back = edit.go(UiEvent.SwipeBack).first
        assertEquals(false, back.pageEdit); assertEquals(page.screen, back.screen)
        assertEquals(Screen.Settings, back.go(UiEvent.SwipeBack).first.screen)
    }

    @Test fun `photos - press opens one, the wheel then flips it, back closes it, then the screen`() {
        val g0 = start.go(UiEvent.TapDeck(DeckId.Photos)).first
        val grid = g0.go(UiEvent.PageRows(4, listOf("qr", "p:a", "p:b", "p:c"), "photos", emptySet(), "p:a")).first
        assertEquals(Screen.Photos, grid.screen)
        // the press runs the row it is on (the screen's action opens the photo by its index)
        val (_, run) = grid.go(hw(R1Event.WheelDown), hw(R1Event.Press))
        assertEquals(listOf<Effect>(Effect.RunRow("photos", "p:b")), run)
        val open = grid.go(hw(R1Event.WheelDown), UiEvent.OpenPhoto(1)).first
        assertEquals(true, open.pageEdit); assertEquals(1, open.pageIndex)
        val flipped = open.go(hw(R1Event.WheelDown)).first
        assertEquals(open.pageNudge + 1, flipped.pageNudge)
        // the press opens the photo's menu; the photo's index waits for it
        val menu = flipped.go(hw(R1Event.Press)).first
        assertEquals(true, menu.itemMenu); assertEquals("1", menu.item)
        assertEquals(1, menu.go(hw(R1Event.Back)).first.pageIndex)
        val closed = open.go(hw(R1Event.Back)).first
        assertEquals(Screen.Photos, closed.screen); assertEquals(false, closed.pageEdit)
        assertEquals(Screen.Clock, closed.go(hw(R1Event.Back)).first.screen)
        assertEquals(false, start.go(UiEvent.TapDeck(DeckId.Photos), UiEvent.PageRows(0, emptyList(), "photos"), hw(R1Event.Press)).first.pageEdit)
        val asked = open.go(UiEvent.AskPhoto("/p.jpg")).first
        assertEquals(Screen.Chat, asked.screen); assertEquals("/p.jpg", asked.chatPhoto)
    }

    @Test fun `camera - a QR card takes the button, the wheel hides it, a text opens «what's in it», hold asks about the frame`() {
        val cam = start.go(hw(R1Event.Double)).first
        assertTrue(cam.screen is Screen.Camera)
        val seen = cam.go(UiEvent.CameraQr("WIFI:T:WPA;S:Home;P:secret123;;")).first
        val (joined, fx) = seen.go(hw(R1Event.Press))
        assertEquals(null, joined.cameraQr); assertEquals(cam.cameraShots, joined.cameraShots)
        assertTrue(fx.single() is Effect.Qr)
        val hidden = seen.go(hw(R1Event.WheelDown)).first
        assertEquals(null, hidden.cameraQr); assertEquals(cam.cameraFront, hidden.cameraFront)
        // a text: nothing goes to the assistant by itself
        val text = seen.copy(cameraQr = "hello").go(hw(R1Event.Press)).first
        assertEquals(Screen.Qr("hello", seen.screen), text.screen); assertEquals(false, text.chatBusy)
        assertEquals(seen.screen, text.go(hw(R1Event.Back)).first.screen)
        // hold: the frame freezes, the panel listens, the shot goes with the question
        val held = cam.go(hw(R1Event.LongStart)).first
        assertEquals(cam.cameraShots + 1, held.cameraShots); assertTrue(held.cameraHold); assertTrue(held.voice)
        val shot = held.go(UiEvent.PhotoTaken("/t.jpg")).first
        val asked = shot.go(hw(R1Event.LongEnd), UiEvent.SpeechFinal("что это")).first
        assertTrue(asked.screen is Screen.Camera); assertEquals("/t.jpg", asked.chat.last().photo)
        assertEquals(false, asked.go(hw(R1Event.Back)).first.cameraHold)
    }

    @Test fun `camera - the press always shoots, the wheel picks the thumbnail for its menu`() {
        val cam = start.go(hw(R1Event.Double)).first
        val shot = cam.go(hw(R1Event.Press), UiEvent.PhotoTaken("/a.jpg")).first
        assertEquals(cam.cameraShots + 1, shot.cameraShots); assertTrue(shot.cameraThumb)
        val picked = shot.go(hw(R1Event.WheelDown)).first
        assertTrue(picked.cameraThumbSel); assertEquals(cam.cameraFront, picked.cameraFront)
        val menu = picked.go(hw(R1Event.Press)).first
        assertTrue(menu.cameraMenu); assertEquals("camera/menu", io.github.sirruf.ember.app.routeKey(menu))
        assertEquals(false, menu.go(hw(R1Event.Back)).first.cameraMenu)
        // the thumbnail gone: the wheel turns the camera again
        val gone = shot.go(UiEvent.CameraThumbGone).first
        assertEquals(!cam.cameraFront, gone.go(hw(R1Event.WheelDown)).first.cameraFront)
        // translate: the answer comes in the voice panel over the camera
        val tr = menu.go(UiEvent.CameraTranslate("/a.jpg")).first
        assertTrue(tr.screen is Screen.Camera); assertTrue(tr.voice); assertTrue(tr.chatBusy); assertEquals("/a.jpg", tr.chat.last().photo)
    }

    @Test fun `camera - pairing and an event ask a second press, a place opens the map`() {
        val cam = start.go(hw(R1Event.Double)).first
        val pair = cam.go(UiEvent.CameraQr("R1P-ABCDE-12345@r1.example.org")).first
        val once = pair.go(hw(R1Event.Press))
        assertTrue(once.first.cameraQrArmed); assertTrue(once.second.isEmpty())
        val twice = once.first.go(hw(R1Event.Press))
        assertTrue(twice.second.single() is Effect.Qr)
        assertEquals(Screen.Settings2(SettingsPage.Server), twice.first.screen)
        val map = cam.go(UiEvent.CameraQr("geo:52.5,13.4"), hw(R1Event.Press)).first
        assertEquals(Screen.Map, map.screen); assertEquals(52.5, map.mapPins.single().lat, 1e-9)
    }

    @Test fun `home deck - the wheel walks the rows and stops at the ends, press opens the row`() {
        val down = { s: UiState, n: Int -> s.go(*Array(n) { hw(R1Event.WheelDown) }).first }
        assertEquals(0, start.go(hw(R1Event.WheelUp)).first.deckIndex) // the seam: a stop first
        assertEquals(listOf(DeckId.Assistant, DeckId.Messages, DeckId.Notes, DeckId.Alarms, DeckId.Player, DeckId.Media, DeckId.Air, DeckId.Games, DeckId.System), start.home)
        assertEquals(start.home.size - 1, down(start, 9).deckIndex) // the last row, then the stop
        assertEquals(Screen.Sms, down(start, 1).go(hw(R1Event.Press)).first.screen)
        assertEquals(Screen.Notes, down(start, 2).go(hw(R1Event.Press)).first.screen)
        assertEquals(Screen.Alarms, down(start, 3).go(hw(R1Event.Press)).first.screen)
        assertEquals(Screen.Player, down(start, 4).go(hw(R1Event.Press)).first.screen)
        assertEquals(Screen.Settings, down(start, 8).go(hw(R1Event.Press)).first.screen)
        // a group: the press opens its rows, the wheel walks them, back returns onto the group's row
        val media = down(start, 5).go(hw(R1Event.Press)).first
        assertEquals(Screen.Clock, media.screen); assertEquals(listOf(DeckId.Photos, DeckId.Recorder, DeckId.Focus), media.home)
        assertEquals(Screen.Photos, media.go(hw(R1Event.Press)).first.screen)
        val rec = down(media, 1).go(hw(R1Event.Press)).first
        assertEquals(Screen.Recorder, rec.screen)
        val home = rec.go(UiEvent.SwipeBack).first
        assertEquals(Screen.Clock, home.screen); assertEquals(DeckId.Recorder, home.home[home.deckIndex]) // still in the group
        val top = home.go(UiEvent.SwipeBack).first
        assertEquals(null, top.deckGroup); assertEquals(DeckId.Media, top.home[top.deckIndex])
        assertEquals(Screen.Focus, down(media, 2).go(hw(R1Event.Press)).first.screen)
        val air = down(start, 6).go(hw(R1Event.Press)).first
        assertEquals(listOf(DeckId.Netrunner, DeckId.Map), air.home)
        assertEquals(Screen.Netrunner, air.go(hw(R1Event.Press)).first.screen)
        assertEquals(Screen.Map, down(air, 1).go(hw(R1Event.Press)).first.screen)
        assertEquals(Screen.Alarms, start.go(UiEvent.TapDeck(DeckId.Alarms)).first.screen)
        assertEquals(emptyList<Effect>(), start.go(hw(R1Event.WheelDown)).second) // no volume on home any more
    }

    @Test fun `home deck - a new row keeps the selection on the same item, sign-in row opens the portal`() {
        val onRadio = start.go(hw(R1Event.WheelDown), hw(R1Event.WheelDown), hw(R1Event.WheelDown), hw(R1Event.WheelDown)).first
        val withPortal = onRadio.go(UiEvent.Deck(DeckId.of(portal = true))).first
        assertEquals(DeckId.Player, withPortal.home[withPortal.deckIndex])
        val back = withPortal.go(UiEvent.Deck(DeckId.of(portal = false))).first
        assertEquals(DeckId.Player, back.home[back.deckIndex])
        val portal = withPortal.go(UiEvent.TapDeck(DeckId.Portal)).first
        assertEquals(Screen.Portal(Screen.Clock), portal.screen)
        // the selected row goes away: the selection stays in range
        val onPortal = start.go(UiEvent.Deck(DeckId.of(portal = true))).first
        assertEquals(0, onPortal.go(UiEvent.Deck(DeckId.of(portal = false))).first.deckIndex)
    }

    @Test fun `the owner page sign-in - the number first, the press lets in, back refuses`() {
        val id = "AbCdEf0123456789_-abcd"; val base = "https://r1.example.org"
        val cam = start.copy(screen = Screen.Camera(Screen.Clock))
        val (asked, fx) = cam.go(UiEvent.CameraQr("$base/login#$id"))
        assertEquals(Screen.WebLogin(base, id, Screen.Clock), asked.screen); assertEquals(listOf<Effect>(Effect.Web(base, id, null)), fx)
        // no number yet: the press does nothing
        assertEquals(emptyList<Effect>(), asked.go(hw(R1Event.Press)).second)
        val ready = asked.go(UiEvent.WebAsked(id, WebAsk.Ready(47, "Chrome · macOS", "US"))).first
        val (sent, ok) = ready.go(hw(R1Event.Press))
        assertEquals(listOf<Effect>(Effect.Web(base, id, true)), ok)
        assertEquals(emptyList<Effect>(), sent.go(hw(R1Event.Press)).second) // once
        assertEquals(Screen.Clock, sent.go(UiEvent.WebAsked(id, null)).first.screen)
        val (left, no) = ready.go(UiEvent.SwipeBack)
        assertEquals(Screen.Clock, left.screen); assertEquals(listOf<Effect>(Effect.Web(base, id, false)), no)
        assertEquals(left, left.go(UiEvent.WebAsked(id, WebAsk.Failed("late"))).first)
        assertEquals(ready, ready.go(UiEvent.WebAsked("another", null)).first)
    }

    @Test fun `the Wi-Fi sign-in page opens from anywhere, scrolls by the wheel and closes when online`() {
        val settings = start.copy(screen = Screen.Settings, shade = true)
        val open = settings.go(UiEvent.OpenPortal).first
        assertEquals(Screen.Portal(Screen.Settings), open.screen); assertEquals(false, open.shade)
        val scrolled = open.go(hw(R1Event.WheelDown), hw(R1Event.WheelDown), hw(R1Event.WheelUp), hw(R1Event.Press)).first
        assertEquals(1, scrolled.portalWheel); assertEquals(open.screen, scrolled.screen)
        val done = scrolled.go(UiEvent.PortalDone(ok = true)).first
        assertEquals(Screen.Settings, done.screen); assertEquals("Интернет есть", done.flash)
        assertEquals(Screen.Settings, open.go(UiEvent.SwipeBack).first.screen)
        // a late «done» elsewhere changes nothing
        assertEquals(start, start.go(UiEvent.PortalDone(ok = false)).first)
    }

    @Test fun `podcasts open from the player, back walks show - podcasts - player`() {
        val radio = start.copy(screen = Screen.Radio)
        val pod = radio.go(UiEvent.Pod(io.github.sirruf.ember.app.PodView.Home)).first
        assertEquals(Screen.Podcasts, pod.screen)
        val show = io.github.sirruf.ember.podcast.Show("https://x/rss", "X")
        val open = pod.go(UiEvent.Pod(io.github.sirruf.ember.app.PodView.Open(show))).first
        assertEquals(io.github.sirruf.ember.app.PodView.Open(show), open.pod)
        val back = open.go(hw(R1Event.Back)).first
        assertEquals(Screen.Podcasts, back.screen); assertEquals(io.github.sirruf.ember.app.PodView.Home, back.pod)
        assertEquals(Screen.Player, back.go(hw(R1Event.Back)).first.screen)
        // Not from elsewhere: a late search result must not pull the person out of another screen.
        assertEquals(Screen.Clock, start.go(UiEvent.Pod(io.github.sirruf.ember.app.PodView.Found)).first.screen)
    }

    @Test fun `notes - hold dictates a note, release saves it, the wheel cancels`() {
        val notes = start.copy(screen = Screen.Notes)
        val (rec, fx) = notes.go(hw(R1Event.LongStart))
        assertEquals(ListenPhase.Recording(""), rec.listen); assertEquals(Screen.Notes, rec.screen)
        assertEquals(listOf(Effect.StartListening), fx)
        assertEquals(listOf(Effect.StopListening), rec.go(hw(R1Event.LongEnd)).second)
        val (saved, sfx) = rec.go(UiEvent.SpeechFinal("купить молоко"))
        assertEquals(listOf(Effect.SaveNote("купить молоко")), sfx)
        assertNull(saved.listen); assertEquals(Screen.Notes, saved.screen)
        // not a chat question
        assertEquals(emptyList<io.github.sirruf.ember.app.ChatMsg>(), saved.chat)
        // the server's clean pass, when on, is waited for; without it the draft is kept
        val refining = rec.go(UiEvent.SpeechFinal("купить малако", refining = true)).first
        assertEquals(ListenPhase.Confirm("купить малако", Refine.Working), refining.listen)
        assertEquals(listOf(Effect.SaveNote("купить молоко")), refining.go(UiEvent.SpeechRefined("купить молоко")).second)
        assertEquals(listOf(Effect.SaveNote("купить малако")), refining.go(UiEvent.SpeechRefined(null)).second)
        // the wheel or back drop the recording and stay on Notes
        val (cancel, cfx) = rec.go(hw(R1Event.WheelUp))
        assertNull(cancel.listen); assertEquals(Screen.Notes, cancel.screen); assertEquals(listOf(Effect.CancelListening), cfx)
        assertEquals(Screen.Notes, rec.go(UiEvent.SwipeBack).first.screen)
        // nothing heard: nothing saved
        assertEquals(emptyList<Effect>(), rec.go(UiEvent.SpeechFinal(" ")).second)
        // the panel does not open over a dictation
        assertEquals(false, rec.go(UiEvent.SwipeDown).first.shade)
    }
    @Test fun `«remove a question» lists the questions and drops any one with its answer, the press brings it back`() {
        val m = { mine: Boolean, s: String -> io.github.sirruf.ember.app.ChatMsg(mine, s) }
        val feed = listOf(m(true, "q1"), m(false, "a1"), m(true, "q2"), m(false, "a2"), io.github.sirruf.ember.app.ChatMsg(false, "tool", hidden = true), m(false, "a2b"), m(true, "q3"), m(false, "a3"))
        val chat = start.copy(screen = Screen.Chat, chatMenu = true, chat = feed)
        val pick = chat.go(UiEvent.ChatPick).first
        assertTrue(pick.chatPick); assertEquals(false, pick.chatMenu); assertEquals("chat/pick", io.github.sirruf.ember.app.routeKey(pick))
        // the one in the middle goes with all its answers; the turn stays (q3 may still be answered)
        val dropped = pick.go(UiEvent.ChatDrop(2)).first
        assertEquals(listOf("q1", "a1", "q3", "a3"), dropped.chat.map { it.text }); assertEquals(false, dropped.chatPick)
        assertEquals(pick.chatTurn, dropped.chatTurn)
        assertEquals(8, dropped.go(hw(R1Event.Press)).first.chat.size)
        assertEquals(4, dropped.go(UiEvent.ChatUndoExpire).first.chat.size)
        // the last one moves the turn on (its late answer must not land)
        assertEquals(chat.chatTurn + 1, pick.go(UiEvent.ChatDrop(6)).first.chatTurn)
        // an answer is not a question; not while asking; back closes the list
        assertEquals(8, pick.go(UiEvent.ChatDrop(1)).first.chat.size)
        assertEquals(8, chat.copy(chatBusy = true).go(UiEvent.ChatDrop(2)).first.chat.size)
        assertEquals(false, pick.go(hw(R1Event.Back)).first.chatPick)
    }
    @Test fun `a press in the chat never wipes it - it opens the menu, «new chat» asks again and can be undone`() {
        val chat = start.copy(screen = Screen.Chat, chat = listOf(io.github.sirruf.ember.app.ChatMsg(true, "q"), io.github.sirruf.ember.app.ChatMsg(false, "a")))
        val menu = chat.go(hw(R1Event.Press)).first
        assertEquals(2, menu.chat.size); assertTrue(menu.chatMenu)
        assertEquals("chat/menu", io.github.sirruf.ember.app.routeKey(menu))
        val cleared = menu.go(UiEvent.ChatClear).first
        assertEquals(0, cleared.chat.size); assertEquals(false, cleared.chatMenu)
        // the press brings it back
        val back = cleared.go(hw(R1Event.Press)).first
        assertEquals(2, back.chat.size); assertNull(back.chatUndo)
        // after the undo window it stays cleared, and the press opens the menu again
        val gone = cleared.go(UiEvent.ChatUndoExpire, hw(R1Event.Press)).first
        assertEquals(0, gone.chat.size); assertTrue(gone.chatMenu)
        // back closes the menu, then the chat
        assertEquals(false, menu.go(hw(R1Event.Back)).first.chatMenu)
    }

    @Test fun idleCameraClosesUnlessTheAssistantIsBusy() {
        val cam = start.go(hw(R1Event.Double)).first
        assertEquals(Screen.Clock, reduce(cam.copy(cameraMenu = true), UiEvent.CameraIdle).first.screen)
        assertTrue(reduce(cam.copy(chatBusy = true), UiEvent.CameraIdle).first.screen is Screen.Camera)
        assertEquals(Screen.Clock, reduce(start, UiEvent.CameraIdle).first.screen)
    }
}

class OpenAppTest {
    private val s = UiState(deck = DeckId.of(false))
    @Test fun opensAppsAndRefusesUnpaired() {
        org.junit.Assert.assertEquals(Screen.Focus, reduce(s, UiEvent.OpenApp("focus")).first.screen)
        org.junit.Assert.assertEquals(Screen.Podcasts, reduce(s, UiEvent.OpenApp("podcasts")).first.screen)
        org.junit.Assert.assertTrue(reduce(s, UiEvent.OpenApp("camera")).first.screen is Screen.Camera)
        org.junit.Assert.assertEquals(s.screen, reduce(s, UiEvent.OpenApp("mesh")).first.screen)
        org.junit.Assert.assertEquals(s.screen, reduce(s, UiEvent.OpenApp("flipper_air")).first.screen)
        org.junit.Assert.assertEquals(s.screen, reduce(s, UiEvent.OpenApp("nonsense")).first.screen)
    }
}
