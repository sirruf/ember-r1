package io.github.sirruf.ember

import io.github.sirruf.ember.ui.t
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.app.MainViewModel
import io.github.sirruf.ember.app.Screen
import io.github.sirruf.ember.app.SheetAt
import io.github.sirruf.ember.app.UiEvent
import io.github.sirruf.ember.input.KeyMap
import io.github.sirruf.ember.input.R1Event
import io.github.sirruf.ember.input.SideButtonDetector
import io.github.sirruf.ember.ui.SettingsPageScreen
import io.github.sirruf.ember.ui.pagePull
import io.github.sirruf.ember.ui.sheetPull
import io.github.sirruf.ember.ui.SettingsScreen
import io.github.sirruf.ember.ui.OsScanlines
import io.github.sirruf.ember.ui.UpdateScreen
import io.github.sirruf.ember.update.UpdateState
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()
    private val side = SideButtonDetector()
    private val handler = Handler(Looper.getMainLooper())
    private val sideTick = Runnable { emit(side.tick(SystemClock.uptimeMillis())); scheduleSide() }

    override fun onCreate(savedInstanceState: Bundle?) {
        io.github.sirruf.ember.diag.Diag.install(this)
        io.github.sirruf.ember.ui.Wheel.load(this)
        io.github.sirruf.ember.ui.TextSize.load(this)
        io.github.sirruf.ember.focus.Focus.load(this)
        io.github.sirruf.ember.game.Games.load(this)
        io.github.sirruf.ember.ui.Night.load(this)
        super.onCreate(savedInstanceState)
        // The screen sleeps by the system timeout (Settings → Display & time); it stays on only while something
        // is going on (recording, waiting for an answer, camera, alarm, update) — see keepAwake in Root.
        registerReceiver(screenOn, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) })
        // A «Погасить экран» cut short (the app stopped first): the timeout comes back.
        wakeUnsleep()
        lifecycleScope.launch { vm.sleep.collect { sleepNow() } }
        handleAlarm(intent)
        handlePhone(intent)
        // In a game the press acts at once, not after the wait for a second one.
        lifecycleScope.launch { vm.state.collect { side.quick = it.screen is Screen.Game && !io.github.sirruf.ember.app.gameCovered(it) } }
        // Three presses (SOS) only while a MESH node is paired.
        lifecycleScope.launch { vm.acc.state.collect { side.triple = io.github.sirruf.ember.accessory.AccKind.Mesh in it.kinds } }
        setContent {
            androidx.compose.runtime.CompositionLocalProvider(io.github.sirruf.ember.ui.LocalOpenPortal provides { vm.dispatch(UiEvent.OpenPortal) }) {
                io.github.sirruf.ember.ui.PowerOn { io.github.sirruf.ember.ui.OsScale { Root(vm) } }
            }
        }
        // After a touch gesture Android eats the first wheel (D-pad) event to leave touch mode, unless the
        // focused view is focusable in touch mode — so keep the Compose root focused that way.
        window.decorView.post {
            (findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0))?.apply {
                isFocusableInTouchMode = true
                defaultFocusHighlightEnabled = false
                requestFocus()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // `--ez ember_boot true` to a running launcher (the system restarts HOME at once): replay the boot screen.
        if (intent.getBooleanExtra("ember_boot", false)) vm.bootReplay.value++
        handleAlarm(intent)
        handlePhone(intent)
    }

    /** Another app asks to write or call a number (the launcher is the default SMS and phone app). */
    private fun handlePhone(intent: Intent?) {
        val i = intent ?: return
        val number = i.data?.schemeSpecificPart?.substringBefore('?')?.let { android.net.Uri.decode(it) }?.let(io.github.sirruf.ember.sms.Sms::cleanNumber)
        when (i.action) {
            Intent.ACTION_SENDTO, Intent.ACTION_SEND ->
                vm.dispatch(UiEvent.SmsOpen(number?.let { io.github.sirruf.ember.app.SmsView.Chat(it) } ?: io.github.sirruf.ember.app.SmsView.Home))
            Intent.ACTION_DIAL, Intent.ACTION_VIEW -> if (i.scheme == "tel" || i.action == Intent.ACTION_DIAL) {
                if (number != null && io.github.sirruf.ember.phone.Calls.dial(this, number)) Unit
                else vm.dispatch(UiEvent.SmsOpen(io.github.sirruf.ember.app.SmsView.Home))
            }
            else -> return
        }
        i.action = null // handled once (a configuration change replays the intent)
    }

    /** An alarm or timer went off (AlarmManager opened us with its id). */
    private fun handleAlarm(intent: Intent?) {
        // Debug builds on the emulator only (the hardware name alone can be faked on a custom image).
        val emu = BuildConfig.DEBUG && (android.os.Build.HARDWARE.contains("ranchu") || android.os.Build.HARDWARE.contains("goldfish"))
        // Emulator only: `am start … --es r1_say "текст"` speaks it (to check the voices without a question).
        if (emu) intent?.getStringExtra("r1_say")?.let { vm.tts.speak(it) }
        if (emu) intent?.getStringExtra("r1_asrcheck")?.let { vm.asrSelfCheck(it) }
        // Emulator only: `--es r1_pair "url|code|k"` pairs with a test server on the Mac.
        if (emu) intent?.getStringExtra("r1_pair")?.split("|")?.takeIf { it.size == 3 }?.let { vm.pairWith(io.github.sirruf.ember.net.R1Protocol.PairInput(it[0], it[1], it[2])) }
        // Emulator only: `--es r1_weblogin "https://…/login#id"` — as if the camera read the owner page's QR.
        if (emu) (intent?.getStringExtra("r1_weblogin")?.let { io.github.sirruf.ember.qr.QrAction.of(it) } as? io.github.sirruf.ember.qr.QrAction.WebLogin)
            ?.let { vm.dispatch(UiEvent.OpenWebLogin(it.base, it.id)) }
        // Emulator only: `--es r1_demo_alarm "t|r|a:minutes:label"` adds a timer, reminder or alarm to see the home screen.
        if (emu) intent?.getStringExtra("r1_demo_alarm")?.split(":", limit = 3)?.takeIf { it.size == 3 }?.let { (k, m, l) ->
            io.github.sirruf.ember.tools.Alarms.add(this, System.currentTimeMillis() + (m.toLongOrNull() ?: 1) * 60_000, l, timer = k == "t", reminder = k == "r")
        }
        // Emulator only: `--es r1_vcf "BEGIN:VCARD…"` imports contacts, as if the owner page sent them.
        if (emu) intent?.getStringExtra("r1_vcf")?.let { io.github.sirruf.ember.contacts.Contacts.import(this, it.replace("\\n", "\n")) }
        // Emulator only: `--es r1_ask "phrase"` asks the assistant, as if typed.
        if (emu) intent?.getStringExtra("r1_ask")?.let { vm.dispatch(UiEvent.OpenApp("assistant")); vm.dispatch(UiEvent.ChatText(it)) }
        // Emulator only: `--es r1_demo_voice "question|answer|play"` opens the voice panel with an answer in it (nothing is asked).
        if (emu) intent?.getStringExtra("r1_demo_voice")?.split("|")?.takeIf { it.size >= 2 }?.let { vm.demoVoice(it[0], it[1], it.size > 2) }
        if (intent?.getBooleanExtra(io.github.sirruf.ember.focus.Focus.EXTRA, false) == true) {
            intent.removeExtra(io.github.sirruf.ember.focus.Focus.EXTRA)
            vm.focusFired()
        }
        val id = intent?.getIntExtra(io.github.sirruf.ember.tools.Alarms.EXTRA_ID, -1) ?: -1
        if (id > 0) {
            vm.ring(id, intent?.getStringExtra(io.github.sirruf.ember.tools.Alarms.EXTRA_LABEL), intent?.getStringExtra(io.github.sirruf.ember.tools.Alarms.EXTRA_KIND))
            intent?.removeExtra(io.github.sirruf.ember.tools.Alarms.EXTRA_ID)
        }
    }

    /** The last key or touch (the night clock waits for half a minute of none). */
    val inputAt = androidx.compose.runtime.mutableLongStateOf(SystemClock.uptimeMillis())
    /** The night clock is on screen: the first key only brings the home back. */
    @Volatile var nightShown = false

    /** The button that woke the R1 is still held: the voice starts (its release asks). */
    @Volatile private var wakeHolding = false
    private val wakeHold = Runnable { wakeHolding = true; emit(listOf(R1Event.LongStart)) }

    /** When the side button woke the R1 up: that press only wakes, it does not open anything. */
    @Volatile private var wokeAt = 0L
    private val screenOn = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            if (i.action == Intent.ACTION_SCREEN_OFF) { wakeUnsleep(); return }
            wokeAt = SystemClock.uptimeMillis()
        }
    }

    /**
     * «Погасить экран» (the shade): the launcher is not the device owner, so it cannot lock; the window goes dark at
     * once and the system timeout drops to its minimum until the screen is off (then, or on the next start, it comes back).
     */
    fun sleepNow() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0f }
        sleeping = true
        if (android.provider.Settings.System.canWrite(this)) runCatching {
            val p = getSharedPreferences("sleep", MODE_PRIVATE)
            if (!p.contains("restore")) p.edit().putInt("restore", io.github.sirruf.ember.admin.SystemSetup.screenTimeout(this)).commit()
            android.provider.Settings.System.putInt(contentResolver, android.provider.Settings.System.SCREEN_OFF_TIMEOUT, 1_000)
        }
    }

    @Volatile private var sleeping = false

    /** The screen went off (or any key or touch came first): the timeout and the brightness come back. */
    fun wakeUnsleep() {
        val p = getSharedPreferences("sleep", MODE_PRIVATE)
        if (p.contains("restore")) runCatching {
            android.provider.Settings.System.putInt(contentResolver, android.provider.Settings.System.SCREEN_OFF_TIMEOUT, p.getInt("restore", 60_000))
            p.edit().remove("restore").commit()
        }
        if (sleeping) {
            sleeping = false
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
    }

    /** Leaving the screen mid-gesture (screen off, another window): the detector forgets it, a hold ends once. */
    override fun onPause() {
        handler.removeCallbacks(sideTick)
        emit(side.reset())
        io.github.sirruf.ember.game.Games.pause()
        super.onPause()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOn) }
        super.onDestroy()
    }

    /** Night clock on: the screen stays on, our window nearly dark; off: back to [restore] (null — the system's). */
    fun keepNight(on: Boolean, restore: Float?) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = if (on) 0.01f else restore ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
    }

    fun keepAwake(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (sleeping) wakeUnsleep()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (sleeping && event.action == KeyEvent.ACTION_DOWN) wakeUnsleep()
        // The side button that woke the R1: a press only wakes; held, it is the voice (from the pocket).
        if (event.keyCode in KeyMap.side && event.downTime <= wokeAt + 400 && SystemClock.uptimeMillis() - wokeAt < 3000) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                wakeHolding = false
                handler.postAtTime(wakeHold, event.downTime + 400)
            }
            if (event.action == KeyEvent.ACTION_UP) {
                handler.removeCallbacks(wakeHold)
                if (wakeHolding) { wakeHolding = false; emit(listOf(R1Event.LongEnd)) }
            }
            return true
        }
        if (nightShown) { if (event.action == KeyEvent.ACTION_UP) inputAt.longValue = SystemClock.uptimeMillis(); return true }
        if (event.action == KeyEvent.ACTION_DOWN) inputAt.longValue = SystemClock.uptimeMillis()
        // The wheel turn that woke the screen (EMBER 0.1.4+) must not also scroll or change the volume.
        if ((event.keyCode in KeyMap.wheelUp || event.keyCode in KeyMap.wheelDown) && event.downTime <= wokeAt + 600 && SystemClock.uptimeMillis() - wokeAt < 3000) return true
        val code = event.keyCode
        io.github.sirruf.ember.ui.Keys.session.value?.let { k ->
            if (code !in KeyMap.side && code !in KeyMap.wheelUp && code !in KeyMap.wheelDown && code != KeyEvent.KEYCODE_ESCAPE && code != KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_DOWN) when (code) {
                    KeyEvent.KEYCODE_DEL -> k.backspace()
                    KeyEvent.KEYCODE_ENTER -> k.submit()
                    KeyEvent.KEYCODE_DPAD_LEFT -> k.moveCursor(-1)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> k.moveCursor(1)
                    else -> event.unicodeChar.takeIf { it > 0 }?.let { k.type(String(Character.toChars(it))) }
                }
                return true
            }
        }
        // Typing in the chat: the keyboard's keys (space, enter, arrows) belong to the text field; the real side button still works.
        if (vm.typing && code !in setOf(KeyEvent.KEYCODE_F1, KeyEvent.KEYCODE_F12, KeyEvent.KEYCODE_BUTTON_1)) return super.dispatchKeyEvent(event)
        val now = SystemClock.uptimeMillis()
        when {
            code in KeyMap.side -> {
                // The mic starts on the press itself (a hold is known only at 400 ms): the first word is not lost.
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) { vm.preArm(); emit(side.onDown(now)) }
                if (event.action == KeyEvent.ACTION_UP) { emit(side.onUp(now)); vm.disarm() }
                scheduleSide()
                return true
            }
            // The wheel is consumed here, else it goes to MediaSession/volume (r1-own-os).
            code in KeyMap.wheelUp -> { if (event.action == KeyEvent.ACTION_DOWN) emit(listOf(R1Event.WheelUp)); return true }
            code in KeyMap.wheelDown -> { if (event.action == KeyEvent.ACTION_DOWN) emit(listOf(R1Event.WheelDown)); return true }
            code == KeyEvent.KEYCODE_ESCAPE || code == KeyEvent.KEYCODE_BACK -> { if (event.action == KeyEvent.ACTION_UP) emit(listOf(R1Event.Back)); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * While an alarm rings, the button turns it off and the wheel snoozes it — but three presses still start the SOS, and the
     * release of a hold that began before the ring still reaches the detector (it would think the button is down).
     */
    private fun emit(events: List<R1Event>) = events.forEach { e ->
        if (vm.ringing.value != null) when (e) {
            R1Event.Triple -> { vm.stopRing(); vm.dispatch(UiEvent.Hw(e)) }
            // The press turns it off; the wheel puts it off (alarm 10 min, timer +1 min).
            R1Event.Press, R1Event.Double, R1Event.LongStart -> vm.stopRing()
            R1Event.WheelUp, R1Event.WheelDown -> vm.snoozeRing()
            else -> vm.dispatch(UiEvent.Hw(e))
        } else vm.dispatch(UiEvent.Hw(e))
    }

    private fun scheduleSide() {
        handler.removeCallbacks(sideTick)
        side.nextDeadline()?.let { handler.postAtTime(sideTick, it) }
    }
}

private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")

@Composable
private fun Root(vm: MainViewModel) {
    val state by vm.state.collectAsState()
    val link by vm.link.collectAsState()
    val pairing by vm.pairing.collectAsState()
    val radio by vm.radio.collectAsState()
    val voiceLang by vm.voiceLang.collectAsState()
    val refineOnServer by vm.refineOnServer.collectAsState()
    val update by vm.updater.state.collectAsState()
    val justUpdated by vm.justUpdated.collectAsState()
    // The 12 words are not for screenshots or a screen recording (the emulator shows them: made-up data there).
    val backupSetup = io.github.sirruf.ember.backup.Backup.state.collectAsState().value.setup
    val phraseKeys = io.github.sirruf.ember.ui.Keys.session.collectAsState().value?.kind == io.github.sirruf.ember.ui.KeyField.Phrase
    val secret = (phraseKeys || backupSetup is io.github.sirruf.ember.backup.Setup.Words || backupSetup is io.github.sirruf.ember.backup.Setup.Quiz) && !(BuildConfig.DEBUG && android.os.Build.HARDWARE.contains("ranchu"))
    val secretWindow = (androidx.compose.ui.platform.LocalContext.current as? android.app.Activity)?.window
    LaunchedEffect(secret) {
        if (secret) secretWindow?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) else secretWindow?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    val batt by vm.battery.state.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            val t = LocalDateTime.now()
            now = t
            delay(((60 - t.second) * 1000L).coerceAtLeast(1000L)) // wake once a minute
        }
    }
    BackHandler { vm.dispatch(UiEvent.Hw(R1Event.Back)) }
    LaunchedEffect(state.flash) { if (state.flash != null) { delay(2000); vm.dispatch(UiEvent.ClearFlash) } }
    val time = now.format(timeFmt)

    val brightness by vm.brightness.collectAsState()
    val volume by vm.volume.collectAsState()
    val wifiState by vm.wifi.state.collectAsState()
    val portal by vm.wifi.portal.state.collectAsState()
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    // Without the system setting (emulator, non-system install) brightness applies to our window.
    LaunchedEffect(brightness) {
        val w = activity?.window
        if (!vm.systemBrightness && w != null) w.attributes = w.attributes.apply { screenBrightness = brightness / 100f }
    }
    LaunchedEffect(state.shade, state.player) { if (state.shade || state.player != SheetAt.Closed) vm.refreshQuick() }
    val ringingNow by vm.ringing.collectAsState()
    val busy = state.listen != null || state.chatBusy || state.screen is Screen.Camera || ringingNow != null ||
        update is io.github.sirruf.ember.update.UpdateState.Downloading || update is io.github.sirruf.ember.update.UpdateState.Installing
    // The snake may go straight for long with no key pressed.
    val snake by io.github.sirruf.ember.game.Games.snake.collectAsState()
    val awake = busy || snake.phase == io.github.sirruf.ember.game.SnakePhase.Running
    LaunchedEffect(awake) { (activity as? MainActivity)?.keepAwake(awake) }
    // The camera keeps the screen on only while it is used: idle for CAMERA_IDLE_MS, it closes.
    LaunchedEffect(state.screen is Screen.Camera) {
        val main = activity as? MainActivity ?: return@LaunchedEffect
        if (state.screen !is Screen.Camera) return@LaunchedEffect
        main.inputAt.longValue = SystemClock.uptimeMillis()
        while (true) {
            delay(5_000)
            if (SystemClock.uptimeMillis() - main.inputAt.longValue >= io.github.sirruf.ember.app.CAMERA_IDLE_MS) vm.dispatch(UiEvent.CameraIdle)
        }
    }

    // What the lists of «Плеер» do.
    val listen = remember(vm) {
        fun list(v: io.github.sirruf.ember.app.PodView) = vm.dispatch(UiEvent.Pod(v))
        io.github.sirruf.ember.ui.ListenActions(now = { vm.dispatch(UiEvent.PlayerAt(SheetAt.Mini)) }, find = { vm.playerFind(it) }, station = { vm.listen(it) }, episode = { vm.listen(it) },
            stations = { vm.dispatch(UiEvent.OpenApp("radio")) }, genres = { list(io.github.sirruf.ember.app.PodView.Genres) }, podcasts = { list(io.github.sirruf.ember.app.PodView.Home) })
    }
    // The player sheet: up from the bottom edge of any screen.
    val sheet = io.github.sirruf.ember.ui.rememberSheetMotion()
    // The voice panel moves the same way; pulled up, it is the chat.
    val voice = io.github.sirruf.ember.ui.rememberVoiceMotion()
    val voiceTop = with(androidx.compose.ui.platform.LocalDensity.current) { io.github.sirruf.ember.ui.VOICE_TOP.toPx() }
    // The pages: sideways they go with the finger, the one before shows from under.
    val pages = io.github.sirruf.ember.ui.rememberPages(state)
    val edgeW = with(androidx.compose.ui.platform.LocalDensity.current) { 28.dp.toPx() }
    Box(
        Modifier.fillMaxSize().background(io.github.sirruf.ember.ui.Os.Void).sheetPull(sheet, at = { vm.state.value.player },
            allowed = { io.github.sirruf.ember.app.playerAllowed(vm.state.value) && io.github.sirruf.ember.ui.Keys.session.value == null && vm.ringing.value == null &&
                (activity as? MainActivity)?.nightShown != true },
            settle = { vm.dispatch(UiEvent.PlayerAt(it)); vm.state.value.player },
        ).sheetPull(voice.m, at = { voiceAt(vm.state.value) }, allowed = { io.github.sirruf.ember.app.voicePullable(vm.state.value) && vm.ringing.value == null },
            grab = { voice.grabs(it, voiceTop) },
            settle = { vm.tts.stop(); vm.dispatch(UiEvent.VoiceAt(it)); voiceAt(vm.state.value) },
        ).pagePull(pages, state = { vm.state.value }, allowed = { x, w ->
            // The map and the sign-in page are moved by the finger: there only from a side edge.
            val sc = vm.state.value.screen
            io.github.sirruf.ember.app.swipesBack(vm.state.value) && ((sc !is Screen.Portal && sc != Screen.Map) || x < edgeW || x > w - edgeW) && io.github.sirruf.ember.app.peekBack(vm.state.value) != null &&
                io.github.sirruf.ember.ui.Keys.session.value == null && vm.ringing.value == null && (activity as? MainActivity)?.nightShown != true
        }, dispatch = { vm.dispatch(it) }).pointerInput(Unit) {
            // A sideways swipe that will go back must not also be a tap: a row under the finger would open on release
            // (the finger stayed inside it), and back would then land on that row's screen. Seen first (Initial pass),
            // the release of such a swipe is consumed, so the row lets it go. Sliders and the map keep their drags.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                if (io.github.sirruf.ember.ui.Keys.session.value != null) return@awaitEachGesture
                val edge = 28.dp.toPx()
                val sc = vm.state.value.screen
                val fromEdge = (sc !is Screen.Portal && sc != Screen.Map) || down.position.x < edge || down.position.x > size.width - edge
                while (true) {
                    val ev = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) {
                        val dx = c.position.x - down.position.x; val dy = c.position.y - down.position.y
                        if (fromEdge && !io.github.sirruf.ember.ui.SliderDrag.active && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.3f && kotlin.math.abs(dx) > 70.dp.toPx()) c.consume()
                        break
                    }
                }
            }
        }.pointerInput(Unit) {
            // Gestures: ← → back, ↓ quick panel (from the top third), ↑ closes the panel. The player sheet has its own (sheetPull).
            // Watched in the Final pass without consuming: lists and buttons inside keep working, and a sideways
            // swipe still goes back even when a scrolling list (Chat, Notes) already took the drag.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Final)
                (activity as? MainActivity)?.inputAt?.longValue = SystemClock.uptimeMillis()
                // Over the keyboard only a sideways swipe above the keys counts: it closes the keyboard.
                if (io.github.sirruf.ember.ui.Keys.session.value != null) {
                    val up = waitForUpOrCancellation(androidx.compose.ui.input.pointer.PointerEventPass.Final) ?: return@awaitEachGesture
                    val dx = up.position.x - down.position.x
                    if (down.position.y < size.height * .45f && kotlin.math.abs(dx) > 70.dp.toPx() && kotlin.math.abs(dx) > kotlin.math.abs(up.position.y - down.position.y) * 1.3f)
                        vm.dispatch(UiEvent.Hw(R1Event.Back))
                    return@awaitEachGesture
                }
                if (vm.tts.speaking.value) vm.tts.stop() // a tap anywhere cuts the speech off
                // On the Wi-Fi sign-in page drags scroll the web page: only the status strip opens the panel,
                // and only a swipe from a side edge goes back (the header «‹» and the Back key still work).
                // The map too: a finger moves the map, so back is a swipe from a side edge.
                val onPortal = vm.state.value.screen is Screen.Portal || vm.state.value.screen == Screen.Map
                val fromTop = if (onPortal) down.position.y < 40.dp.toPx() else down.position.y < size.height / 3f
                // Either edge: from the left → , from the right ← .
                val fromEdge = io.github.sirruf.ember.app.swipesBack(vm.state.value) && (!onPortal || down.position.x < 28.dp.toPx() || down.position.x > size.width - 28.dp.toPx())
                // Under the open player sheet the screen takes no vertical swipes.
                val onSheet = vm.state.value.player != SheetAt.Closed || vm.state.value.voice && down.position.y > size.height / 3f
                var last = down.position
                var scrolledInside = false
                var slid = false
                while (true) {
                    val ev = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Final)
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (c.isConsumed && c.positionChanged()) scrolledInside = true
                    if (io.github.sirruf.ember.ui.SliderDrag.active) slid = true
                    last = c.position
                    if (!c.pressed) break
                }
                io.github.sirruf.ember.ui.SliderDrag.active = false
                val dx = last.x - down.position.x
                val dy = last.y - down.position.y
                val min = 70.dp.toPx()
                when {
                    // back without a page to pull (a menu, the panel, the player): either way sideways
                    slid || sheet.took || voice.m.took || pages.took -> Unit // a slider, a sheet or the page was dragged, not a swipe
                    kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.3f && kotlin.math.abs(dx) > min -> if (fromEdge) vm.dispatch(UiEvent.SwipeBack)
                    onSheet || onPortal && !fromTop -> Unit
                    scrolledInside -> Unit // a list scrolled: that was not a gesture for us
                    kotlin.math.abs(dy) > kotlin.math.abs(dx) && dy > min && fromTop -> vm.dispatch(UiEvent.SwipeDown)
                    kotlin.math.abs(dy) > kotlin.math.abs(dx) && dy < -min -> vm.dispatch(UiEvent.SwipeUp)
                }
            }
        },
    ) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val playerNow by io.github.sirruf.ember.radio.RadioPlayer.state.collectAsState()
        // iOS-like motion: a page slides in over the last one, and back it goes with the finger or on a spring.
        // The voice panel covers the screen and has the chat on it already: nothing to move.
        io.github.sirruf.ember.ui.PageStack(pages, state, still = voice.covers, dispatch = { vm.dispatch(it) }) { page, state, current, send ->
            // The page host: the route this content is drawn for (a screen sliding out reports nothing that counts),
            // the row asking «press again», and the header selection.
            val s = state.screen
            val route = if (current || pages.guess(page)) io.github.sirruf.ember.app.routeKey(state) else "gone:$s"
            val selectedId = state.pageIds.getOrNull(state.pageIndex)?.takeIf { state.pageRoute == route }
            val host = remember(route, state.confirm, state.pageIndex < 0, selectedId) {
                io.github.sirruf.ember.ui.PageHost(route, state.confirm.takeIf { current }, state.pageIndex < 0, selectedId,
                    report = { count, ids, danger, focus -> send(UiEvent.PageRows(count, ids, route, danger, focus)) },
                    tap = { id -> send(UiEvent.TapRow(route, id)) },
                    back = { send(UiEvent.SwipeBack) }.takeIf { s != Screen.Clock && s != Screen.Welcome })
            }
            val settingsDeps = if (s is Screen.Settings2 || s == Screen.Settings) io.github.sirruf.ember.ui.SettingsDeps(link, pairing, vm::pair, vm::unpair, vm.wifi, radio, voiceLang,
                vm::nextVoiceLang, refineOnServer, vm::toggleRefine, vm::nextUiLang, update, vm.updater.versionName, vm::checkUpdate,
                vm.os.state.collectAsState().value, vm::osAction, vm.bt, vm.acc, onBack = { send(UiEvent.SwipeBack) },
                onTutorial = { send(UiEvent.OpenTutorial) }, onSubPage = { send(UiEvent.SubPage(it)) }) else null
            val headerFocus = ((s == Screen.Settings && state.settingsIndex < 0) || (s != Screen.Settings && state.pageIndex < 0))
            androidx.compose.runtime.CompositionLocalProvider(io.github.sirruf.ember.ui.LocalPage provides host,
                io.github.sirruf.ember.ui.LocalLive provides current, io.github.sirruf.ember.ui.LocalHeaderFocus provides headerFocus) {
            // Not under the finger: the camera and the sign-in page start only when they are really there.
            if ((s is Screen.Camera || s is Screen.Portal) && pages.guess(page)) Box(Modifier.fillMaxSize()) else when (s) {
                Screen.Clock -> {
                    val notes by io.github.sirruf.ember.tools.Notes.flow(ctx).collectAsState()
                    io.github.sirruf.ember.ui.HomeScreen(
                        now = now, deck = state.home, group = state.deckGroup?.title, onGroupBack = { vm.dispatch(UiEvent.SwipeBack) }, index = state.deckIndex, link = link, battery = batt, radio = radio,
                        radioOn = playerNow.playing, notes = notes?.size ?: 0, version = vm.updater.versionName,
                        flash = state.flash.takeIf { !state.shade }, acc = vm.acc.state.collectAsState().value, meshUnread = vm.acc.mesh.state.collectAsState().value.unreadTotal, smsUnread = vm.smsUnread.collectAsState().value, missedAlarms = vm.missed.collectAsState().value.size,
                        assistant = when {
                            state.chatBusy -> t("deck.v.thinking")
                            state.chat.any { it.queuedAt != null } -> t("deck.v.queued", "n" to state.chat.count { it.queuedAt != null })
                            !link.coreConnected -> t("set.v.offline").uppercase()
                            else -> ""
                        },
                        places = io.github.sirruf.ember.map.Places.flow(ctx).collectAsState().value.orEmpty().size,
                    ) { send(UiEvent.TapDeck(it)) }
                }
                Screen.Chat -> ChatPage(vm, state, link.coreConnected, send)
                Screen.Settings -> SettingsScreen(state.settingsIndex, state.flash, settingsDeps!!) { send(UiEvent.TapSettings(it)) }
                Screen.Radio -> {
                    val rs by io.github.sirruf.ember.radio.RadioPlayer.state.collectAsState()
                    val loading by vm.radioLoading.collectAsState()
                    LaunchedEffect(Unit) { vm.radioOpened() }
                    io.github.sirruf.ember.ui.RadioScreen(rs.popular, loading, state.pageIndex, state.pagePress, state.flash.takeIf { !state.shade },
                        { send(UiEvent.PageRows(it)) }) { vm.listen(it) }
                }
                Screen.Podcasts -> {
                    val ps by io.github.sirruf.ember.podcast.Podcasts.state.collectAsState()
                    val dl by io.github.sirruf.ember.podcast.Downloads.state.collectAsState()
                    val found by vm.found.collectAsState()
                    io.github.sirruf.ember.ui.PodcastScreen(state.pod, ps, found, dl, state.pageIndex, state.pagePress, state.flash.takeIf { !state.shade },
                        { send(UiEvent.PageRows(it)) }, listen, io.github.sirruf.ember.ui.PodActions(open = { vm.podOpen(it) }, sub = { vm.podSub(it) },
                            deleteAll = { io.github.sirruf.ember.podcast.Downloads.deleteAll(); send(UiEvent.Note(t("mainactivity.downloads_deleted"))) }))
                }
                Screen.Alarms -> {
                    LaunchedEffect(current) { if (current) vm.missedSeen() }
                    io.github.sirruf.ember.ui.AlarmListScreen(state.pageIndex, state.pagePress, state.flash.takeIf { !state.shade }, { send(UiEvent.PageRows(it)) },
                        item = state.item, editing = state.pageEdit, nudge = state.pageNudge,
                        onOpen = { id, edit -> send(UiEvent.OpenItem(id, menu = true, edit = edit)) },
                        onEdit = { send(UiEvent.PageEdit(it)) }, onClose = { send(UiEvent.CloseItem) })
                }
                Screen.Sms -> io.github.sirruf.ember.ui.SmsScreen(state.sms, state.pageIndex, state.pagePress, state.pageNudge, state.itemMenu, state.listen.takeIf { !state.voice },
                    state.flash.takeIf { !state.shade }, onRows = { send(UiEvent.PageRows(it)) }, onOpen = { send(UiEvent.SmsOpen(it)) },
                    onNote = { send(UiEvent.Note(it)) }, onCloseMenu = { send(UiEvent.CloseItem) },
                    item = state.item, onItem = { send(UiEvent.OpenItem(it, menu = true)) })
                is Screen.Call -> io.github.sirruf.ember.ui.CallScreen(state.pageIndex, state.pagePress, state.flash.takeIf { !state.shade }) { send(UiEvent.PageRows(it)) }
                Screen.Notes -> io.github.sirruf.ember.ui.NotesScreen(state.listen.takeIf { !state.voice }, state.pageIndex, state.pagePress, state.flash.takeIf { !state.shade },
                    { send(UiEvent.PageRows(it)) }, item = state.item, menu = state.itemMenu, nudge = state.pageNudge,
                    onOpen = { send(UiEvent.OpenItem(it)) }, onClose = { send(UiEvent.CloseItem) })
                is Screen.Camera -> io.github.sirruf.ember.ui.CameraScreen(state.cameraFront, state.cameraShots, forChat = s.returnTo == Screen.Chat,
                    onNote = { send(UiEvent.Note(it)) }, onSaved = { send(UiEvent.PhotoTaken(it)) },
                    qr = state.cameraQr, onQr = { if (io.github.sirruf.ember.qr.QrAction.of(it) !is io.github.sirruf.ember.qr.QrAction.WebLogin) io.github.sirruf.ember.qr.QrHistory.add(ctx, it); send(UiEvent.CameraQr(it)) }, qrArmed = state.cameraQrArmed,
                    last = state.cameraLast, thumb = state.cameraThumb, thumbSel = state.cameraThumbSel, menu = state.cameraMenu, menuIndex = state.pageIndex,
                    frozen = state.cameraHold && state.voice, onThumbGone = { send(UiEvent.CameraThumbGone) },
                    onThumbTap = { if (state.cameraThumbSel) send(UiEvent.Hw(io.github.sirruf.ember.input.R1Event.Press)) else send(UiEvent.Hw(io.github.sirruf.ember.input.R1Event.WheelDown)) },
                    onTranslate = { send(UiEvent.CameraTranslate(it)) }, onAsk = { send(UiEvent.AskPhoto(it)) })
                Screen.Player -> io.github.sirruf.ember.ui.PlayerScreen(state.pageIndex, state.pagePress, state.flash.takeIf { !state.shade },
                    { send(UiEvent.PageRows(it)) }, listen)
                Screen.Welcome -> io.github.sirruf.ember.ui.WelcomeScreen(vm.wifi, pairing, link, state.pageIndex, state.pagePress, state.flash.takeIf { !state.shade },
                    { send(UiEvent.PageRows(it)) }) { send(it) }
                is Screen.Tour -> io.github.sirruf.ember.ui.TourScreen(s.step)
                is Screen.Qr -> if (s.raw == null) io.github.sirruf.ember.ui.QrListScreen(state.pageIndex, state.flash.takeIf { !state.shade }) { send(UiEvent.OpenQr(it)) }
                    else io.github.sirruf.ember.ui.QrViewScreen(s.raw, state.itemMenu, state.pageIndex, state.pageNudge, state.flash.takeIf { !state.shade },
                        onAsk = { raw -> send(UiEvent.AskQr(raw)) },
                        onNote = { raw -> io.github.sirruf.ember.tools.Notes.add(ctx, raw.take(io.github.sirruf.ember.tools.Notes.MAX_LEN)); send(UiEvent.Note(t("qr.noted"))); send(UiEvent.SwipeBack) })
                is Screen.Settings2 -> SettingsPageScreen(s.page, settingsDeps!!, state.pageIndex, state.pagePress, state.flash.takeIf { !state.shade },
                    state.pageEdit, state.pageNudge, { send(UiEvent.PageEdit(it)) }) { send(UiEvent.PageRows(it)) }
                Screen.Map -> {
                    val mesh = vm.acc.mesh.state.collectAsState().value
                    val meshOn = io.github.sirruf.ember.accessory.AccKind.Mesh in vm.acc.state.collectAsState().value.kinds
                    val marks = if (!meshOn) emptyList() else mesh.recent.mapNotNull { n -> if (n.lat != null && n.lon != null && n.num != mesh.myNum) io.github.sirruf.ember.ui.MapMark(n.lat, n.lon, n.label) else null }
                    val places = io.github.sirruf.ember.map.Places.flow(androidx.compose.ui.platform.LocalContext.current).collectAsState().value.orEmpty()
                        .map { io.github.sirruf.ember.ui.MapMark(it.lat, it.lon, it.label) }
                    io.github.sirruf.ember.ui.MapScreen(state.mapPins, state.mapRoute, marks, places, state.pageNudge, state.pagePress, state.flash.takeIf { !state.shade },
                        io.github.sirruf.ember.ui.I18n.lang.code,
                        lastFix = { vm.location(0) }, freshFix = { vm.location(30_000) }) { send(UiEvent.Note(it)) }
                }
                is Screen.Game -> {
                    val note = state.flash.takeIf { !state.shade }
                    val hold = io.github.sirruf.ember.app.gameCovered(state) || note != null || ringingNow != null
                    if (s.kind == io.github.sirruf.ember.app.GameKind.Snake) io.github.sirruf.ember.ui.SnakeScreen(state.pagePress, state.pageNudge, hold, note)
                    else io.github.sirruf.ember.ui.TilesScreen(state.pagePress, state.pageNudge, note)
                }
                Screen.Focus -> {
                    val f by io.github.sirruf.ember.focus.Focus.state.collectAsState()
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    io.github.sirruf.ember.ui.FocusScreen(f, state.pagePress, state.pageNudge, state.flash.takeIf { !state.shade },
                        { io.github.sirruf.ember.focus.Focus.start(ctx) }, { io.github.sirruf.ember.focus.Focus.pause(ctx) }, { io.github.sirruf.ember.focus.Focus.resume(ctx) },
                        { io.github.sirruf.ember.focus.Focus.reset(ctx); send(UiEvent.Note(t("mainactivity.reset"))) }, { io.github.sirruf.ember.focus.Focus.minutes(ctx, it) }) { io.github.sirruf.ember.focus.Focus.setMinutes(ctx, it) }
                }
                Screen.Recorder -> {
                    val live by io.github.sirruf.ember.recorder.Recorder.live.collectAsState()
                    val recs by io.github.sirruf.ember.recorder.Recordings.list.collectAsState()
                    io.github.sirruf.ember.ui.RecorderScreen(live, recs, state.recOpen, state.pageIndex, state.pagePress, state.pageNudge, state.pageEdit, state.flash.takeIf { !state.shade },
                        { send(UiEvent.PageRows(it)) }, vm::recStart, vm::recStop, { send(UiEvent.RecOpen(it)) }, { vm.recProcess(it) }, vm::recDelete,
                        { send(UiEvent.PageEdit(it)) }, menu = state.itemMenu)
                }
                Screen.Netrunner -> {
                    val air by vm.airSignals.collectAsState(emptyList())
                    val accs by vm.acc.state.collectAsState()
                    val heard by vm.acc.flipper.air.collectAsState()
                    if (state.pageEdit) io.github.sirruf.ember.ui.AirScreen(vm.acc, state.pageIndex, state.pagePress, state.flash.takeIf { !state.shade }) { send(UiEvent.PageRows(it)) }
                    else io.github.sirruf.ember.ui.NetrunnerScreen(air, state.hunt, state.pageNudge, state.pagePress, state.flash.takeIf { !state.shade },
                        { send(UiEvent.PageRows(it)) }, { send(UiEvent.Hunt(it)) },
                        air = accs.of(io.github.sirruf.ember.accessory.AccKind.Flipper) != null, airHeard = heard.signals.size,
                        onAir = { send(UiEvent.PageEdit(true)) })
                }
                Screen.Photos -> io.github.sirruf.ember.ui.PhotosScreen(state.pageIndex, state.pagePress, state.pageEdit, state.pageNudge, state.flash.takeIf { !state.shade },
                    onRows = { send(UiEvent.PageRows(it)) }, onSelect = { send(UiEvent.PageSelect(it)) },
                    onView = { send(UiEvent.PageEdit(it)) }, onAsk = { send(UiEvent.AskPhoto(it)) },
                    menu = state.itemMenu, photoAt = state.item?.toIntOrNull(), onMenuClosed = { send(UiEvent.CloseItem) },
                    onOpenPhoto = { send(UiEvent.OpenPhoto(it)) }, onQrList = { send(UiEvent.OpenQr(null)) })
                is Screen.Device -> if (s.kind == io.github.sirruf.ember.accessory.AccKind.Mesh) io.github.sirruf.ember.ui.MeshScreen(state.mesh, vm.acc, state.pageIndex, state.pagePress,
                    state.pageNudge, state.listen, state.flash.takeIf { !state.shade }, onRows = { send(UiEvent.PageRows(it)) },
                    onOpen = { send(UiEvent.MeshOpen(it)) }, onSend = vm::meshSend, onPosition = vm::meshPosition,
                    onGone = { send(UiEvent.SwipeBack) }, sosSent = vm.sos.collectAsState().value?.sent, onSosStop = { vm.sosCancel() }, onOk = { vm.okSend() })
                else if (state.flipCards) io.github.sirruf.ember.ui.CardsScreen(vm.acc, state.pageIndex, state.pagePress, state.flash.takeIf { !state.shade }) { send(UiEvent.PageRows(it)) }
                else io.github.sirruf.ember.ui.FlipperScreen(vm.acc, state.pageEdit, state.flipAxis, state.pageIndex, state.pagePress, state.flash.takeIf { !state.shade },
                    { send(UiEvent.PageRows(it)) }, { send(UiEvent.PageEdit(it)) }, { send(UiEvent.FlipCards) }) { send(UiEvent.SwipeBack) }
                is Screen.WebLogin -> io.github.sirruf.ember.ui.WebLoginScreen(s.base, state.webAsk, state.flash.takeIf { !state.shade }) { send(UiEvent.Hw(io.github.sirruf.ember.input.R1Event.Press)) }
                is Screen.Portal -> io.github.sirruf.ember.ui.PortalScreen(portal, state.portalWheel) { portal?.network?.let(vm.wifi.portal::recheck) }
            }
            }
        }
        // «Press again» waits 4 s.
        LaunchedEffect(state.confirm) { if (state.confirm != null) { delay(4000); vm.dispatch(UiEvent.ConfirmExpire) } }
        // A running SOS stays on every screen: a SIGNAL strip at the top (stop it in MESH: «Отбой» or «Я в порядке»).
        val sosRun by vm.sos.collectAsState()
        sosRun?.let { r ->
            if (state.screen != Screen.Device(io.github.sirruf.ember.accessory.AccKind.Mesh)) io.github.sirruf.ember.ui.OsScale {
                Box(Modifier.fillMaxWidth().background(io.github.sirruf.ember.ui.Os.Signal).padding(horizontal = 18.dp, vertical = 3.dp)) {
                    io.github.sirruf.ember.ui.OsText(if (r.sent == 0) t("sos.strip.sending") else t("sos.strip.on", "n" to r.sent),
                        io.github.sirruf.ember.ui.OsType.Small, color = io.github.sirruf.ember.ui.Os.Void)
                }
            }
        }
        val pp = io.github.sirruf.ember.podcast.PodcastPlayer
        io.github.sirruf.ember.ui.PlayerSheet(sheet, if (state.voice) SheetAt.Closed else state.player, volume, state.flash.takeIf { state.player != SheetAt.Closed },
            remember(vm) { io.github.sirruf.ember.ui.PlayerActions(
                toggle = { io.github.sirruf.ember.ui.Playback.set() }, volume = { vm.setLevel(io.github.sirruf.ember.app.ShadeRow.Volume, it) },
                at = { vm.dispatch(UiEvent.PlayerAt(it)) }, favorite = { vm.radioFavorite(it) },
                sleep = { radio -> if (radio) vm.radioSleep() else { val m = pp.nextSleep(); vm.dispatch(UiEvent.Note(if (m > 0) t("mainactivity.sleep_in_min", "m" to m) else t("mainactivity.sleep_timer_off"))) } },
                record = { vm.streamRec()?.let { vm.dispatch(UiEvent.Note(it.uppercase())) } }, seek = { pp.seek(it) },
                download = { io.github.sirruf.ember.podcast.Downloads.start(it); vm.dispatch(UiEvent.Note(t("mainactivity.downloading_over_wi_fi"))) },
                choose = { vm.dispatch(UiEvent.OpenApp("player")) }) })
        // The voice panel: over the screen the person stays on (in the chat the question grows in the chat itself).
        val speaking by vm.speaking.collectAsState()
        io.github.sirruf.ember.ui.VoiceSheet(voice, open = state.voice, toChat = state.voiceFull, dim = state.screen !is Screen.Camera, canClose = state.listen == null,
            onAt = { vm.dispatch(UiEvent.VoiceAt(it)) }, onLanded = { vm.dispatch(UiEvent.VoiceLanded) },
            panel = {
                io.github.sirruf.ember.ui.VoicePanel(state.chat, state.voiceStart, state.chatBusy, state.listen, state.chatScroll, state.flash.takeIf { state.voice && !state.shade },
                    state.toolAsk, state.chatOffer != null, speaking, state.voicePlays || state.voiceShown || state.chatOffer != null, voice, onFull = { vm.dispatch(UiEvent.VoiceAt(SheetAt.Full)) }) { vm.dispatch(UiEvent.VoiceClose) }
            }) { ChatPage(vm, state, link.coreConnected) }
        androidx.compose.animation.AnimatedVisibility(
            visible = state.shade,
            enter = androidx.compose.animation.slideInVertically(androidx.compose.animation.core.spring(dampingRatio = 0.82f, stiffness = 420f)) { -it } + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.slideOutVertically(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 520f)) { -it } + androidx.compose.animation.fadeOut(),
        ) {
            io.github.sirruf.ember.ui.QuickPanel(
                index = state.shadeIndex, brightness = brightness, volume = volume, wifiOn = wifiState.enabled, offline = io.github.sirruf.ember.admin.Offline.on.collectAsState().value,
                onTap = { vm.dispatch(UiEvent.TapShade(it)) }, onSet = vm::setLevel, flash = state.flash,
                lines = io.github.sirruf.ember.ui.shadeLines(link, radio, batt, wifiState, vm.acc.state.collectAsState().value, vm.acc.mesh.state.collectAsState().value,
                    remember(state.shade) { io.github.sirruf.ember.tools.Alarms.list(ctx).firstOrNull { it.enabled && it.at > System.currentTimeMillis() } }),
                log = state.log, logIndex = state.logIndex, onLog = { vm.dispatch(UiEvent.TapLog(it)) },
                editing = state.shadeEdit, onEditDone = { vm.dispatch(UiEvent.ShadeEditOff) },
            )
        }
        // The EMBER keyboard covers the screen while it is open (the wheel and the button go to it).
        val keys by io.github.sirruf.ember.ui.Keys.session.collectAsState()
        keys?.let { io.github.sirruf.ember.ui.KeyboardScreen(it) }
        val showUpdate = justUpdated != null || update is UpdateState.Installing ||
            (update as? UpdateState.Downloading)?.shown == true
        if (showUpdate) UpdateScreen(update, justUpdated)
        // Night clock: drawn over the home, dim, the screen kept on (it is on the charger).
        val main = activity as? MainActivity
        val tick by androidx.compose.runtime.produceState(SystemClock.uptimeMillis()) { while (true) { value = SystemClock.uptimeMillis(); delay(5000) } }
        val night = main != null && io.github.sirruf.ember.ui.Night.due(io.github.sirruf.ember.ui.Night.enabled, batt?.plugged == true, now.hour,
            state.screen == Screen.Clock && !state.shade && state.player == SheetAt.Closed && state.listen == null && ringingNow == null && keys == null && !state.sos,
            tick - main.inputAt.longValue)
        LaunchedEffect(night) {
            main?.nightShown = night
            main?.keepNight(night, if (vm.systemBrightness) null else brightness / 100f)
        }
        if (night) {
            val next = remember(now) { io.github.sirruf.ember.tools.Alarms.list(main!!).firstOrNull { it.enabled && it.at > System.currentTimeMillis() && !it.timer } }
            Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume(); main?.inputAt?.longValue = SystemClock.uptimeMillis() } }) {
                io.github.sirruf.ember.ui.NightClock(now, next)
            }
        }
        val ringing by vm.ringing.collectAsState()
        ringing?.let { io.github.sirruf.ember.ui.AlarmScreen(time, it, vm.ringKind) { vm.stopRing() } }
        if (state.sos) {
            val mesh = vm.acc.mesh.state.collectAsState().value
            val l by androidx.compose.runtime.produceState<android.location.Location?>(null) { value = vm.location(0) }
            val names = io.github.sirruf.ember.mesh.Sos.targets(mesh).map { mesh.title(it).uppercase() }
            io.github.sirruf.ember.ui.SosScreen(
                targets = t("mainactivity.goes_to") + names.joinToString(t("mainactivity.and")),
                position = l?.let { "⌖ %.4f %s · %.4f %s".format(java.util.Locale.US, kotlin.math.abs(it.latitude), if (it.latitude >= 0) "N" else "S",
                    kotlin.math.abs(it.longitude), if (it.longitude >= 0) "E" else "W") + (if (it.hasAccuracy()) " · ±${it.accuracy.toInt()} M" else "") }
                    ?: t("mainactivity.position_at_sending"),
                meta = listOfNotNull(batt?.let { t("mainactivity.bat", "percent" to it.percent) }, t("mainactivity.again_every_5_min")).joinToString(" · "),
                onCancel = { vm.dispatch(UiEvent.SosCancel) },
            ) { vm.dispatch(UiEvent.SosFire) }
        }
        // Boot: once per device boot, over everything; a tap skips it.
        val act = ctx as? android.app.Activity
        var booting by remember { mutableStateOf(io.github.sirruf.ember.ui.BootGate.shouldShow(ctx, act?.intent?.getBooleanExtra("ember_boot", false) == true)) }
        val replay by vm.bootReplay.collectAsState()
        LaunchedEffect(replay) { if (replay > 0) booting = true }
        if (booting) Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); booting = false } }) {
            io.github.sirruf.ember.ui.BootScreen(listOf(
                io.github.sirruf.ember.ui.BootCheck("Server link") { if (vm.link.value.coreConnected) "OK" else if (vm.pairing.value != null) "WAIT" else "----" },
                io.github.sirruf.ember.ui.BootCheck("Voice on-device") { "OK" },
                io.github.sirruf.ember.ui.BootCheck("Wi-Fi") { if (vm.radio.value.via == io.github.sirruf.ember.net.DataVia.Wifi) "OK" else "OFF" },
            )) { booting = false }
        }
        // Sun mode: at a high brightness (outdoors) the scanlines go, they only dim the text there.
        if (brightness < SUN_BRIGHTNESS) io.github.sirruf.ember.ui.OsScale { Box(Modifier.fillMaxSize()) { OsScanlines(state.screen::class) } }
    }
}

/** Brightness (%) from which the screen is in sun mode: no scanlines. */
private const val SUN_BRIGHTNESS = 85

private fun voiceAt(s: io.github.sirruf.ember.app.UiState): SheetAt = if (!s.voice) SheetAt.Closed else if (s.voiceFull) SheetAt.Full else SheetAt.Mini

/** The chat: a screen of its own, and what the voice panel turns into when it is pulled up. */
@Composable
private fun ChatPage(vm: MainViewModel, state: io.github.sirruf.ember.app.UiState, online: Boolean, send: (UiEvent) -> Unit = { vm.dispatch(it) }) =
    io.github.sirruf.ember.ui.ChatScreen(state.chat, state.chatBusy, state.chatScroll, state.listen, state.chatPhoto,
                        online = online, speaking = vm.speaking.collectAsState().value, flash = state.flash.takeIf { !state.shade },
                        onSend = { send(UiEvent.ChatText(it)) }, onCamera = { send(UiEvent.ChatCamera) },
                        onDropPhoto = { send(UiEvent.ChatDropPhoto) }, ask = state.toolAsk,
                        menu = state.chatMenu, pick = state.chatPick, menuIndex = state.pageIndex, undo = state.chatUndo != null, offer = state.chatOffer != null,
                        typeSignal = state.chatType, onEvent = send)
