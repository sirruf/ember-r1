package io.github.sirruf.ember.app

import io.github.sirruf.ember.ui.t

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.sirruf.ember.data.LinkState
import io.github.sirruf.ember.data.LinkMonitor
import io.github.sirruf.ember.net.HttpError
import io.github.sirruf.ember.net.Pairing
import io.github.sirruf.ember.net.R1Client
import io.github.sirruf.ember.net.R1Protocol
import io.github.sirruf.ember.admin.R1AdminReceiver
import io.github.sirruf.ember.net.Radio
import io.github.sirruf.ember.net.RadioMonitor
import io.github.sirruf.ember.speech.SherpaSpeechEngine
import io.github.sirruf.ember.speech.SpeechLang
import io.github.sirruf.ember.speech.SpeechUpdate
import io.github.sirruf.ember.update.Updater
import io.github.sirruf.ember.wifi.WifiController
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

sealed interface PairingState {
    data object Unpaired : PairingState
    data object Working : PairingState
    data class Paired(val pairing: Pairing) : PairingState
    data class Failed(val message: String) : PairingState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val client = R1Client(app)
    private val repo = LinkMonitor(client, viewModelScope)
    private val settings = app.getSharedPreferences("r1-settings", android.content.Context.MODE_PRIVATE)
    init { io.github.sirruf.ember.ui.I18n.lang = io.github.sirruf.ember.ui.UiLang.of(settings.getString("ui_lang", null)) }
    private val _voiceLang = MutableStateFlow(SpeechLang.of(settings.getString("voice_lang", null)))
    val voiceLang: StateFlow<SpeechLang> = _voiceLang.asStateFlow()
    private val _refineOnServer = MutableStateFlow(settings.getBoolean("refine_on_server", true))
    /** Settings → Голос: after release the phrase also goes to the paired server for clean text. */
    val refineOnServer: StateFlow<Boolean> = _refineOnServer.asStateFlow()
    private var refineJob: Job? = null
    val updater = Updater(app, client)

    /** Settings → Об устройстве → Обновление. Also once a day in the background. */
    fun checkUpdate() { viewModelScope.launch { updater.checkAndInstall(manual = true) } }

    /** EMBER itself (A/B over the air, EMBER 0.1.5+). */
    val os = io.github.sirruf.ember.update.OsUpdater(app, client).also { it.attach() }
    fun osAction() {
        if (os.state.value is io.github.sirruf.ember.update.OsState.NeedsReboot) os.reboot()
        else viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { os.checkAndApply() }
    }

    /** «Обновлено до X» after the restart into a new version; cleared after a few seconds. */
    private val _justUpdated = MutableStateFlow(updater.takeJustUpdated())
    val justUpdated: StateFlow<String?> = _justUpdated.asStateFlow()
    /** Dictation on the keyboard speaks the layout's language (⇄ RU / EN), not the voice setting. */
    @Volatile private var dictLang: SpeechLang? = null
    init { io.github.sirruf.ember.speech.SpeechPack.init(app); io.github.sirruf.ember.speech.VoicePack.init(app) }
    private val speech: SherpaSpeechEngine = SherpaSpeechEngine(app, { dictLang ?: _voiceLang.value }).also { it.preload(viewModelScope) }

    /** Answers read aloud on the R1; any touch, key, hold or a stop word cuts it off. */
    val tts = io.github.sirruf.ember.speech.TtsEngine(app) { _voiceLang.value == SpeechLang.Es }.also { t ->
        t.preload()
        // Builds without the voices inside fetch them once (Wi-Fi), then load the one in use.
        io.github.sirruf.ember.speech.VoicePack.ensure(app, viewModelScope) { t.preload() }
        t.onStarted = { text ->
            android.os.Handler(android.os.Looper.getMainLooper()).post { io.github.sirruf.ember.radio.RadioPlayer.duck(true) }
            speech.watchStopWords(text) { android.os.Handler(android.os.Looper.getMainLooper()).post { t.stop() } }
        }
        t.onStopped = {
            speech.stopWatching()
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                io.github.sirruf.ember.radio.RadioPlayer.duck(_state.value.listen is ListenPhase.Recording)
            }
        }
    }
    val speaking: StateFlow<Boolean> get() = tts.speaking

    /** Emulator self-check: TTS → resample to 16 kHz → ASR; logs both. */
    fun asrSelfCheck(text: String) = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
        val (s, rate) = tts.synthesize(text) ?: run { android.util.Log.w("EmberCheck", "tts failed"); return@launch }
        val n = (s.size.toLong() * 16_000 / rate).toInt()
        val r = FloatArray(n) { i -> val x = i.toDouble() * rate / 16_000; val j = x.toInt().coerceAtMost(s.size - 2); (s[j] + (s[j + 1] - s[j]) * (x - j)).toFloat() }
        val (heard, ms) = speech.transcribe(r, _voiceLang.value)
        android.util.Log.i("EmberCheck", "said='$text' heard='$heard' asr=${ms}ms")
    }
    val wifi = WifiController(app)
    val bt = io.github.sirruf.ember.bluetooth.BluetoothController(app)
    /** MESH node and Flipper over BLE (Settings → Devices); paired ones get a home row. */
    val acc = io.github.sirruf.ember.accessory.Accessories(app, bt)
    /** Charge and cable, live. */
    val battery = io.github.sirruf.ember.power.Battery(app)
    private val radioMonitor = RadioMonitor(app).also { R1AdminReceiver.grantOwnPermissions(app); it.start() }
    val radio: StateFlow<Radio> = radioMonitor.radio

    private val _state = MutableStateFlow(UiState(chat = loadChat(), chatSummary = settings.getString("chat_summary", null)))
    val netrunner = io.github.sirruf.ember.netrunner.Netrunner(app)

    // ---- Dictaphone ----
    private val recServer = object : io.github.sirruf.ember.recorder.RecServer {
        override suspend fun speech(pcm: ByteArray): String {
            if (_voiceLang.value != SpeechLang.Es) return client.speech(pcm)
            // The server hears Russian and English only; Spanish is done here.
            check(SpeechLang.Es.here) { packLine() }
            return speech.transcribe(FloatArray(pcm.size / 2) { ((pcm[it * 2].toInt() and 0xff) or (pcm[it * 2 + 1].toInt() shl 8)) / 32768f }, SpeechLang.Es).first
        }
        override suspend fun summary(text: String) = client.recordingSummary(text)
    }
    fun recStart() {
        // No start sound: the mic would take it in, and the recognizer hears words in it.
        io.github.sirruf.ember.recorder.Recorder.start(getApplication())
    }
    fun recStop() = io.github.sirruf.ember.recorder.Recorder.stop(getApplication())

    /** Record what plays now (radio or podcast) for [minutes]; a second call stops. An error text, or null when it started or stopped. */
    fun streamRec(minutes: Int = 60): String? {
        val sr = io.github.sirruf.ember.recorder.StreamRec
        if (sr.live.value != null) { sr.stop(); return null }
        val r = io.github.sirruf.ember.radio.RadioPlayer.state.value
        val p = io.github.sirruf.ember.podcast.PodcastPlayer.state.value
        val (key, label) = when {
            r.playing && r.station != null -> io.github.sirruf.ember.radio.RadioPlayer.key(r.station) to t("common.radio") + r.station.name
            p.episode != null && p.playing -> "pod:" + p.episode.id to p.episode.show
            else -> return t("mainviewmodel.nothing_is_playing_start")
        }
        sr.start(getApplication(), key, label, minutes)
        dispatch(UiEvent.Note(t("mainviewmodel.recording_min", "minutes" to minutes)))
        return null
    }
    fun recDelete(id: Long) = io.github.sirruf.ember.recorder.Recordings.delete(getApplication(), id)
    /** A focus phase ran out (AlarmManager opened us): the screen on, a sound, what comes next. */
    fun focusFired() {
        val n = io.github.sirruf.ember.focus.Focus.fired(getApplication()) ?: return
        wakeScreen()
        io.github.sirruf.ember.audio.Sfx.play(Cue.Notify, force = true)
        dispatch(UiEvent.Note(log = true, text = when (n.phase) {
            io.github.sirruf.ember.focus.FocusPhase.Break -> t("mainviewmodel.round_done_min_break", "n" to n.length / 60_000)
            else -> if (n.round == 1) t("mainviewmodel.all_rounds_done") else t("mainviewmodel.break_over_round", "round" to n.round)
        }))
    }

    // ---- Podcasts ----
    private val _found = MutableStateFlow(io.github.sirruf.ember.ui.PlayerFind())
    /** The search in «Плеер»: stations and podcasts together. */
    val found: StateFlow<io.github.sirruf.ember.ui.PlayerFind> = _found.asStateFlow()
    private var findJob: kotlinx.coroutines.Job? = null

    /** By name and by genre at once (a Russian genre word goes as the catalogue's English tag), and the podcasts. A new search drops the old one. */
    fun playerFind(q: String) {
        val text = q.trim().takeIf { it.isNotEmpty() } ?: return
        findJob?.cancel()
        _found.value = io.github.sirruf.ember.ui.PlayerFind(text, loading = true)
        dispatch(UiEvent.Pod(PodView.Found))
        findJob = viewModelScope.launch {
            val tag = io.github.sirruf.ember.radio.Genres.tag(text)
            val byName = async { runCatching { client.radioSearch(name = text, limit = 20) } }
            val byTag = async { runCatching { io.github.sirruf.ember.radio.Genres.rank(client.radioSearch(tag = tag, limit = 20), tag) } }
            val shows = async { runCatching { client.podcastSearch(text) } }
            val n = byName.await(); val g = byTag.await(); val p = shows.await()
            // A genre's own stations go first; for a name, the stations called so.
            val genre = io.github.sirruf.ember.radio.Genres.shown.any { it.second == tag }
            val st = if (genre) g.getOrDefault(emptyList()) + n.getOrDefault(emptyList()) else n.getOrDefault(emptyList()) + g.getOrDefault(emptyList())
            _found.value = io.github.sirruf.ember.ui.PlayerFind(text, stations = st.distinctBy { it.name.lowercase() }.take(30), shows = p.getOrDefault(emptyList()),
                failed = n.isFailure && g.isFailure && p.isFailure)
        }
    }
    fun podOpen(show: io.github.sirruf.ember.podcast.Show) = viewModelScope.launch {
        dispatch(UiEvent.Pod(PodView.Open(show)))
        io.github.sirruf.ember.podcast.Podcasts.busy(true)
        runCatching { client.podcastFeed(show) }
            .onSuccess { io.github.sirruf.ember.podcast.Podcasts.setEpisodes(show.feed, it); io.github.sirruf.ember.podcast.Podcasts.busy(false) }
            .onFailure { io.github.sirruf.ember.podcast.Podcasts.busy(false, t("mainviewmodel.could_not_load_episodes")) }
    }
    fun podSub(show: io.github.sirruf.ember.podcast.Show) {
        val on = io.github.sirruf.ember.podcast.Podcasts.toggleSub(show)
        dispatch(UiEvent.Note(if (on) t("mainviewmodel.subscribed") else t("mainviewmodel.unsubscribed")))
    }

    fun recProcess(id: Long) = viewModelScope.launch {
        val note = io.github.sirruf.ember.recorder.Recordings.process(getApplication(), id, recServer)
        if (note != null) {
            io.github.sirruf.ember.tools.Notes.add(getApplication(), note)
            dispatch(UiEvent.Note(t("mainviewmodel.transcript_ready_summary_in"), log = true))
        } else if (io.github.sirruf.ember.recorder.Recordings.get(id)?.status == io.github.sirruf.ember.recorder.RecStatus.Failed)
            dispatch(UiEvent.Note(t("mainviewmodel.transcription_failed_retry_in"), log = true))
    }
    /** Wi-Fi and Bluetooth from the scanner, MESH nodes heard in the last 10 minutes (their SNR). */
    val airSignals: kotlinx.coroutines.flow.Flow<List<io.github.sirruf.ember.netrunner.Signal>> by lazy {
        kotlinx.coroutines.flow.combine(netrunner.signals, acc.mesh.state) { air, m ->
            val cut = System.currentTimeMillis() / 1000 - 600
            val mesh = m.nodes.values.filter { it.num != m.myNum && it.lastHeard > cut && it.snr != null }.map { n ->
                io.github.sirruf.ember.netrunner.Signal("!%08x".format(n.num), io.github.sirruf.ember.netrunner.SignalKind.Mesh, n.label + (n.longName.takeIf { it.isNotBlank() && it != n.label }?.let { " · $it" } ?: ""),
                    n.snr!!.toInt(), n.lastHeard * 1000, n.hops?.let { "MESH · " + io.github.sirruf.ember.ui.hopsText(it) } ?: "MESH")
            }
            (air + mesh).sortedWith(compareBy<io.github.sirruf.ember.netrunner.Signal> { it.kind != io.github.sirruf.ember.netrunner.SignalKind.Tag }
                .thenByDescending { if (it.kind == io.github.sirruf.ember.netrunner.SignalKind.Mesh) it.rssi * 3 - 60 else it.rssi })
        }
    }
    // Declared before the init that watches it (MESH gate).
    private val _sos = MutableStateFlow<SosRun?>(null)
    val sos: StateFlow<SosRun?> = _sos.asStateFlow()
    init { io.github.sirruf.ember.radio.RadioPlayer.init(app); io.github.sirruf.ember.podcast.Podcasts.init(app); io.github.sirruf.ember.accessory.Cards.init(app); io.github.sirruf.ember.recorder.RecPlans.load(app); io.github.sirruf.ember.podcast.PodcastPlayer.init(app); io.github.sirruf.ember.audio.NowSession.init(app); io.github.sirruf.ember.audio.Sfx.init(app); io.github.sirruf.ember.ui.Words.init(app) }

    /** The chat's text field has focus: keys go to it. */
    @Volatile var typing = false

    // --- Radio ---
    private val _radioLoading = MutableStateFlow(false)
    val radioLoading: StateFlow<Boolean> = _radioLoading.asStateFlow()

    /** First visit: popular stations of the R1's country (SIM, else locale). */
    fun radioOpened() {
        if (io.github.sirruf.ember.radio.RadioPlayer.state.value.popular.isNotEmpty() || _radioLoading.value) return
        viewModelScope.launch {
            _radioLoading.value = true
            runCatching { client.radioSearch(country = homeCountry(), limit = 20) }
                .onSuccess { io.github.sirruf.ember.radio.RadioPlayer.setPopular(it) }
                .onFailure { dispatch(UiEvent.Note(t("mainviewmodel.radio_catalogue_unavailable"))) }
            _radioLoading.value = false
        }
    }

    private fun homeCountry(): String {
        val tm = getApplication<Application>().getSystemService(android.telephony.TelephonyManager::class.java)
        return (tm?.networkCountryIso?.takeIf { it.length == 2 } ?: tm?.simCountryIso?.takeIf { it.length == 2 }
            ?: java.util.Locale.getDefault().country).uppercase()
    }

    /** A press on a station: it plays, and the sheet shows it (on the one that plays already — only the sheet). */
    fun listen(st: io.github.sirruf.ember.radio.Station) {
        val on = io.github.sirruf.ember.radio.RadioPlayer.state.value.let { it.playing && it.station?.id == st.id }
        if (!on) { io.github.sirruf.ember.radio.RadioPlayer.play(st); viewModelScope.launch { client.radioClick(st.id) } }
        dispatch(UiEvent.PlayerAt(SheetAt.Mini))
    }

    fun listen(ep: io.github.sirruf.ember.podcast.Episode) {
        val on = io.github.sirruf.ember.podcast.PodcastPlayer.state.value.let { it.playing && it.episode?.id == ep.id }
        if (!on) io.github.sirruf.ember.podcast.PodcastPlayer.play(ep)
        dispatch(UiEvent.PlayerAt(SheetAt.Mini))
    }

    fun radioSleep() {
        val m = io.github.sirruf.ember.radio.RadioPlayer.nextSleep()
        dispatch(UiEvent.Note(if (m > 0) t("mainviewmodel.radio_stops_in_min", "m" to m) else t("mainviewmodel.sleep_timer_off")))
    }

    fun radioFavorite(st: io.github.sirruf.ember.radio.Station) {
        val on = io.github.sirruf.ember.radio.RadioPlayer.toggleFavorite(st)
        dispatch(UiEvent.Note(if (on) t("mainviewmodel.added_to_favourites") else t("mainviewmodel.removed_from_favourites")))
    }

    /** Voice tools for the radio: search through our server, play here. */
    /** The assistant's way into MESH (mesh_read, mesh_nodes, mesh_send). */
    private val meshLink = object : io.github.sirruf.ember.tools.MeshLink {
        override fun state() = acc.mesh.state.value
        override fun linked() = acc.state.value.of(io.github.sirruf.ember.accessory.AccKind.Mesh)?.let { acc.state.value.linkOf(it) } == io.github.sirruf.ember.accessory.AccLink.On
        override fun send(key: String, text: String) = acc.mesh.sendText(key, text)
    }

    private val radioTools = object : io.github.sirruf.ember.tools.RadioTools {
        override suspend fun search(name: String, country: String, tag: String) =
            client.radioSearch(name, country, tag, limit = 10).also { if (it.isNotEmpty()) io.github.sirruf.ember.radio.RadioPlayer.setFound(it) }
        override fun click(id: String) { viewModelScope.launch { client.radioClick(id) } }
        override fun setVolume(percent: Int) = this@MainViewModel.setVolume(percent)
        override fun volume(): Int = _volume.value
    }
    private val appHub = object : io.github.sirruf.ember.tools.AppHub {
        override fun open(app: String): String? {
            val before = _state.value.screen
            dispatch(UiEvent.OpenApp(app))
            val opened = _state.value.screen != before || app in setOf("assistant")
            return when {
                opened -> null
                app in setOf("mesh", "flipper", "flipper_air", "flipper_cards") -> t("mainviewmodel.error_not_paired")
                else -> null
            }
        }
        override fun setBrightness(percent: Int): Int { this@MainViewModel.setBrightness(percent); return _brightness.value }
        override fun wifiStatus(): String { wifi.refresh(); val w = wifi.state.value
            return if (!w.enabled) t("mainviewmodel.wi_fi_off") else w.current?.let { t("mainviewmodel.wi_fi_on_connected", "x" to it) } ?: t("mainviewmodel.wi_fi_on_not") }
        override fun setWifi(on: Boolean): String { wifi.setEnabled(on); return if (on) t("mainviewmodel.wi_fi_turning_on") else t("mainviewmodel.wi_fi_off") }
        override fun btStatus(): String { bt.refresh(); val b = bt.state.value
            if (!b.enabled) return t("mainviewmodel.bluetooth_off")
            val on = b.paired.filter { it.connected }.map { it.name } + acc.state.value.paired.filter { acc.state.value.linkOf(it) == io.github.sirruf.ember.accessory.AccLink.On }.map { it.kind.title }
            return t("mainviewmodel.bluetooth_on") + if (on.isEmpty()) t("mainviewmodel.nothing_connected") else t("mainviewmodel.connected") + on.distinct().joinToString() }
        override fun setBt(on: Boolean): String { bt.setEnabled(on); return if (on) t("mainviewmodel.bluetooth_turning_on") else t("mainviewmodel.bluetooth_off_the_mesh") }
        override suspend fun updateCheck(): String = runCatching { updater.available() }.fold(
            { v -> if (v == null) "стоит последняя версия лаунчера" else "есть версия $v: поставить можно в «Системе» → «Обновление»" },
            { "ошибка: сервер не ответил" })
        override suspend fun listen(seconds: Int) = io.github.sirruf.ember.tools.AppTools.scanFor(netrunner, seconds)
        override fun flipperStatus(): String {
            val a = acc.state.value.of(io.github.sirruf.ember.accessory.AccKind.Flipper) ?: return "Flipper не сопряжён"
            if (acc.state.value.linkOf(a) != io.github.sirruf.ember.accessory.AccLink.On) return "Flipper сопряжён, но сейчас не на связи"
            val f = acc.flipper.state.value
            return "Flipper на связи" + (f.power["charge_level"]?.let { ", заряд $it%" + if (f.power["charge_state"] == "charging") ", заряжается" else "" } ?: "") + ", прошивка ${f.firmware}"
        }
        override fun flipperAir(): String {
            val a = acc.flipper.air.value
            if (a.phase != io.github.sirruf.ember.accessory.AirPhase.On) return "приём на Flipper не включён: его включает экран «Эфир» (open_app flipper_air)"
            val mhz = "%.2f МГц".format(a.freq / 1e6)
            return if (a.signals.isEmpty()) "слушаю $mhz, пока ничего не слышно" + (a.rssi?.let { ", уровень ${it.toInt()} dBm" } ?: "")
            else "слушаю $mhz, слышно: " + a.signals.take(6).joinToString { "${it.title} ${it.detail} (${it.count} раз)" }
        }
        override fun flipperCards(): String {
            val c = acc.flipper.card.value
            if (c.reads.isEmpty()) return if (c.phase == io.github.sirruf.ember.accessory.AirPhase.On) "ждёт карту: приложи её к Flipper" else "карт не читалось: открой «Карты» (open_app flipper_cards)"
            // Numbers stay on the R1: the model hears the kind and the name only.
            return "прочитано: " + c.reads.take(5).joinToString { r ->
                val known = io.github.sirruf.ember.accessory.Cards.known(r, c.flipper)
                r.type + (known?.name?.takeIf { it.isNotBlank() }?.let { " «$it»" } ?: " (незнакомая)") }
        }
        override fun recStart(): Boolean = io.github.sirruf.ember.recorder.Recorder.start(getApplication())
        override fun recStop() { this@MainViewModel.recStop() }
        // The assistant offers the map («Открыть карту ›» in the chat or the panel); it does not jump there by itself.
        override fun showMap(pins: List<io.github.sirruf.ember.ui.MapPin>) = dispatch(UiEvent.ChatOffer(UiEvent.MapShow(pins)))
        override suspend fun lastFix() = if (geoForAssistant(getApplication())) location(0) else null
        override suspend fun route(to: io.github.sirruf.ember.ui.MapPin, mode: String, from: Pair<Double, Double>?): String {
            val start = from ?: (if (geoForAssistant(getApplication())) location(20_000) else null)?.let { it.latitude to it.longitude }
                ?: return t("mainviewmodel.no_start_no_gps")
            val lang = io.github.sirruf.ember.ui.I18n.lang.code
            val r = runCatching { client.mapRoute(start, to.lat to to.lon, mode, lang) }.getOrElse { return t("mainviewmodel.error_the_route_server") }
                ?: return t("mainviewmodel.no_route_between_these")
            dispatch(UiEvent.ChatOffer(UiEvent.MapShow(listOf(to), r)))
            return io.github.sirruf.ember.tools.AppTools.routeLine(r)
        }
        override suspend fun locate() = if (geoForAssistant(getApplication())) location(20_000) else null
        override fun streamRec(action: String, minutes: Int): String {
            val sr = io.github.sirruf.ember.recorder.StreamRec
            val live = sr.live.value
            return when (action) {
                "stop" -> if (live == null) t("mainviewmodel.nothing_was_recording") else { sr.stop(); t("mainviewmodel.recording_stopped_min_transcription", "n" to live.ms / 60_000) }
                "status" -> live?.let { t("mainviewmodel.recording_of_min", "label" to it.label, "n" to it.ms / 60_000, "of" to it.limitMs / 60_000) } ?: t("mainviewmodel.not_recording")
                else -> if (live != null) t("mainviewmodel.already_recording", "label" to live.label) else streamRec(minutes)?.let { t("mainviewmodel.error", "x" to it) }
                    ?: t("mainviewmodel.recording_for_min_then", "label" to sr.live.value?.label, "minutes" to minutes)
            }
        }
    }
    private val podcastSource = object : io.github.sirruf.ember.tools.PodcastSource {
        override suspend fun search(q: String) = client.podcastSearch(q)
        override suspend fun episodes(show: io.github.sirruf.ember.podcast.Show) = client.podcastFeed(show)
    }
    val state: StateFlow<UiState> = _state.asStateFlow()
    val link: StateFlow<LinkState> = repo.link

    private val _pairing = MutableStateFlow<PairingState>(
        client.pairing()?.let { PairingState.Paired(it) } ?: PairingState.Unpaired
    )
    val pairing: StateFlow<PairingState> = _pairing.asStateFlow()

    private var listenJob: Job? = null

    // The first run: once, on a device that is not paired yet; one already paired never sees it.
    init {
        if (!settings.getBoolean("welcomed", false)) {
            if (_pairing.value is PairingState.Paired) settings.edit().putBoolean("welcomed", true).apply()
            else viewModelScope.launch { dispatch(UiEvent.OpenWelcome, quiet = true) }
        }
    }

    // The reducer knows when the dictaphone holds the microphone (a hold then says so instead of starting the voice).
    init {
        viewModelScope.launch {
            var was: Boolean? = null
            io.github.sirruf.ember.recorder.Recorder.live.collect { l -> val on = l != null; if (on != was) { was = on; dispatch(UiEvent.RecBusy(on), quiet = true) } }
        }
    }

    init {
        wifi.portal.start()
        battery.start()
        bt.start()
        acc.start()
        // A MESH text for us: a flash, unless that conversation is open.
        acc.mesh.onText = { who, m ->
            val open = _state.value.screen == Screen.Device(io.github.sirruf.ember.accessory.AccKind.Mesh) && (_state.value.mesh as? io.github.sirruf.ember.app.MeshView.Chat)?.key == m.key
            viewModelScope.launch {
                val run = _sos.value
                if (run != null && m.at > run.since && io.github.sirruf.ember.mesh.Sos.isAnswer(acc.mesh.state.value, m))
                    sosStop(t("mainviewmodel.sos_answered", "who" to who, "text" to m.text.take(50)))
                else {
                    val mode = io.github.sirruf.ember.audio.Sfx.mesh(getApplication())
                    // In a focus round MESH keeps quiet (the note is still there, in the shade).
                    val loud = !io.github.sirruf.ember.focus.Focus.state.value.quiet && (mode == 1 || (mode == 0 && acc.mesh.state.value.personal(m)))
                    if (loud) { wakeScreen(); io.github.sirruf.ember.audio.Sfx.play(Cue.Mesh, force = true) }
                    if (!open) dispatch(UiEvent.Note("◆ $who: ${m.text.take(60)}", log = true, mesh = m.key))
                    else dispatch(UiEvent.Note("◆ $who: ${m.text.take(60)}", log = true, mesh = m.key, pop = false), quiet = true)
                }
            }
        }
        viewModelScope.launch { acc.notes.collect { dispatch(UiEvent.Note(it, log = true)) } }
        phoneStart()
        // Pairing or forgetting an accessory adds or takes away its home row.
        viewModelScope.launch {
            acc.state.map { it.kinds }.distinctUntilChanged().collect { k ->
                dispatch(UiEvent.Deck(DeckId.of(portal = wifi.portal.state.value?.confirmed == true, k)), quiet = true)
            }
        }
        // MESH opens only with the node on the line (or while an SOS runs: its stop row is there).
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(acc.state, sos) { st, run ->
                val node = st.of(io.github.sirruf.ember.accessory.AccKind.Mesh)
                val btOn = (app.getSystemService(android.content.Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter?.isEnabled == true
                when {
                    node == null || run != null -> null
                    !btOn -> t("mainviewmodel.bluetooth_is_off")
                    st.linkOf(node) != io.github.sirruf.ember.accessory.AccLink.On -> t("mainviewmodel.mesh_node_not_linked")
                    else -> null
                }
            }.distinctUntilChanged().collect { dispatch(UiEvent.MeshBlock(it), quiet = true) }
        }
        // «Нетраннер» listens to the air only while its screen is open.
        viewModelScope.launch {
            _state.map { it.screen == Screen.Netrunner }.distinctUntilChanged().collect { if (it) netrunner.start() else netrunner.stop() }
        }
        io.github.sirruf.ember.recorder.Recordings.load(app)
        io.github.sirruf.ember.recorder.Recorder.finished = { id ->
            io.github.sirruf.ember.recorder.Recordings.added(app, id)
            if (io.github.sirruf.ember.recorder.Recordings.get(id) != null) recProcess(id)
        }
        io.github.sirruf.ember.recorder.StreamRec.finished = { id, source ->
            io.github.sirruf.ember.recorder.Recordings.added(app, id, source)
            if (io.github.sirruf.ember.recorder.Recordings.get(id) != null) {
                dispatch(UiEvent.Note(t("mainviewmodel.broadcast_recorded_transcribing"), log = true))
                recProcess(id)
            } else dispatch(UiEvent.Note(t("mainviewmodel.nothing_recorded")))
        }
        viewModelScope.launch { io.github.sirruf.ember.update.KeyboardPack.ensure(app) }
        // Diagnostics, as Settings → Data allows: saved crash reports and a start event, once the network is up.
        viewModelScope.launch {
            kotlinx.coroutines.delay(30_000)
            if (client.pairing() == null) return@launch
            val (events, files) = io.github.sirruf.ember.diag.Diag.pending(app, battery.state.value?.percent, radio.value.via.name.lowercase())
            if (events.length() == 0) return@launch
            runCatching { client.telemetry(events) }.onSuccess { files.forEach { it.delete() } }
                .onFailure { android.util.Log.w("EmberDiag", "telemetry not sent: ${it.message}") }
        }
        viewModelScope.launch {
            // Low battery: a note at 15 % and at 5 % (once each per discharge), spoken too when answers are spoken.
            var warned: Int? = null
            var plugged: Boolean? = null
            battery.state.collect { b ->
                b ?: return@collect
                if (plugged == false && b.plugged) io.github.sirruf.ember.audio.Sfx.play(Cue.Charge)
                plugged = b.plugged
                val (next, due) = io.github.sirruf.ember.power.LowBattery.step(b, warned)
                warned = next
                if (due != null) {
                    val text = t("mainviewmodel.battery_put_the_r1", "percent" to b.percent)
                    io.github.sirruf.ember.audio.Sfx.play(Cue.BatteryLow)
                    dispatch(UiEvent.Note(text, log = true), quiet = true)
                    if (speakAnswers(getApplication()) && !tts.speaking.value) tts.speak(text)
                }
            }
        }
        viewModelScope.launch {
            // The network got internet (or went away) while its sign-in page is open: close it.
            var was: io.github.sirruf.ember.wifi.Portal? = null
            wifi.portal.state.collect { p ->
                // A network waiting for its sign-in page puts «Wi-Fi sign-in» on top of the home deck.
                dispatch(UiEvent.Deck(DeckId.of(portal = p?.confirmed == true, acc.state.value.kinds)), quiet = true)
                if (p?.confirmed == true && !(was?.confirmed == true && was?.network == p.network) && state.value.screen !is Screen.Portal)
                    dispatch(UiEvent.Note(t("portal.asks", "ssid" to (p.ssid ?: "Wi-Fi")), log = true), quiet = true)
                if (was != null && p?.network != was?.network) dispatch(UiEvent.PortalDone(ok = wifiHasInternet(was!!.network)))
                was = p
            }
        }
        io.github.sirruf.ember.admin.Offline.init(app)
        io.github.sirruf.ember.admin.SystemSetup.run(app)
        repo.start()
        io.github.sirruf.ember.admin.Cellular.watch(app)
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(io.github.sirruf.ember.radio.RadioPlayer.state, io.github.sirruf.ember.podcast.PodcastPlayer.state) { r, p ->
                io.github.sirruf.ember.ui.Playback.now(r, p) != null }.distinctUntilChanged().collect { dispatch(UiEvent.PlayerOn(it), quiet = true) }
        }
        io.github.sirruf.ember.map.MapTiles.dir = java.io.File(app.cacheDir, "map")
        io.github.sirruf.ember.map.MapTiles.fetcher = { keys, lang -> client.mapTiles(keys, lang) }
        // A network with internet (after boot, a reconnect, Wi-Fi back): check the server now, not at the next poll.
        (app.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).registerDefaultNetworkCallback(
            object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(n: android.net.Network, caps: android.net.NetworkCapabilities) {
                    if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) && !repo.link.value.coreConnected) repo.kick()
                }
                override fun onLost(n: android.net.Network) { repo.kick() }
            })
        // The link is back: questions asked without it go now (fresh ones; the stale are marked).
        viewModelScope.launch {
            repo.link.map { it.coreConnected }.distinctUntilChanged().collect { on -> if (on) dispatch(UiEvent.ChatFlush(System.currentTimeMillis()), quiet = true) }
        }
        // Screen off: the link check sleeps (each one wakes Wi-Fi); screen on: check at once.
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                val off = i.action == android.content.Intent.ACTION_SCREEN_OFF
                repo.asleep = off
                if (!off) repo.kick()
            }
        }, android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_SCREEN_OFF); addAction(android.content.Intent.ACTION_SCREEN_ON)
        })
        io.github.sirruf.ember.backup.Backup.init(app, client, viewModelScope)
        if (!_voiceLang.value.here) loadVoice()
        if (_justUpdated.value != null) viewModelScope.launch { kotlinx.coroutines.delay(3_000); _justUpdated.value = null }
        viewModelScope.launch {
            kotlinx.coroutines.delay(UPDATE_FIRST_MS)
            while (true) { updater.checkAndInstall(); kotlinx.coroutines.delay(UPDATE_EVERY_MS) }
        }
    }

    /** Settings → Голос → Язык: next language, remembered, loaded in the background. */
    /** Interface language; switching it moves the voice to the same language (it can be changed back separately). */
    fun nextUiLang() {
        val l = io.github.sirruf.ember.ui.I18n.lang.next()
        io.github.sirruf.ember.ui.I18n.lang = l
        val voice = SpeechLang.entries.firstOrNull { it.code == l.code } ?: _voiceLang.value
        _voiceLang.value = voice
        settings.edit().putString("ui_lang", l.code).putString("voice_lang", voice.code).apply()
        loadVoice()
    }

    fun nextVoiceLang() {
        val l = _voiceLang.value.next()
        _voiceLang.value = l
        settings.edit().putString("voice_lang", l.code).apply()
        loadVoice()
    }

    /** The chosen language's models into memory; Spanish ones from the server first, if they are not here. */
    private fun loadVoice() {
        if (_voiceLang.value.here) { speech.preload(viewModelScope); tts.preload() }
        else io.github.sirruf.ember.speech.SpeechPack.ensure(getApplication(), client, viewModelScope, { _voiceLang.value == SpeechLang.Es }) { loadVoice() }
    }

    private fun packLine() = io.github.sirruf.ember.ui.packLine(io.github.sirruf.ember.speech.SpeechPack.state.value)

    fun toggleRefine() {
        val v = !_refineOnServer.value
        _refineOnServer.value = v
        settings.edit().putBoolean("refine_on_server", v).apply()
    }

    /** Clean pass on the server; the draft stays if it is off, offline or slower than [REFINE_TIMEOUT_MS]. */
    private fun refine(pcm: ByteArray) {
        refineJob?.cancel()
        refineJob = viewModelScope.launch {
            val text = withTimeoutOrNull(REFINE_TIMEOUT_MS) { runCatching { client.speech(pcm) }.getOrNull() }
            dispatch(UiEvent.SpeechRefined(text))
        }
    }

    fun pair(raw: String) {
        val input = R1Protocol.parsePairInput(raw)
            ?: run { _pairing.value = PairingState.Failed(t("mainviewmodel.code_looks_like_r1p")); return }
        pairWith(input)
    }

    fun pairWith(input: io.github.sirruf.ember.net.R1Protocol.PairInput) {
        _pairing.value = PairingState.Working
        viewModelScope.launch {
            _pairing.value = try {
                PairingState.Paired(client.pair(input)).also { repo.start() }
            } catch (e: HttpError) {
                PairingState.Failed(when (e.code) {
                    "bad_code" -> t("mainviewmodel.wrong_or_expired_code")
                    "server_key_mismatch" -> t("mainviewmodel.server_key_does_not")
                    else -> t("mainviewmodel.server", "code" to e.code)
                })
            } catch (e: Exception) {
                PairingState.Failed(t("mainviewmodel.cant_reach", "https" to input.url.removePrefix("https://")))
            }
        }
    }

    fun unpair() {
        client.forget()
        repo.reset()
        _pairing.value = PairingState.Unpaired
    }

    private fun wifiHasInternet(n: android.net.Network): Boolean = runCatching {
        getApplication<Application>().getSystemService(android.net.ConnectivityManager::class.java).getNetworkCapabilities(n)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }.getOrDefault(false)

    fun refresh() = viewModelScope.launch { repo.refresh() }

    override fun onCleared() {
        tts.stop()
        radioMonitor.stop()
        battery.stop()
    }

    // Quick panel: brightness (system setting when allowed, else this window), volume, Wi-Fi.
    private val audio = app.getSystemService(android.media.AudioManager::class.java)
    private val _brightness = MutableStateFlow(readBrightness())
    val brightness: StateFlow<Int> = _brightness.asStateFlow()
    private val _volume = MutableStateFlow(readVolume())
    val volume: StateFlow<Int> = _volume.asStateFlow()
    val systemBrightness: Boolean get() = android.provider.Settings.System.canWrite(getApplication())

    private fun readBrightness(): Int =
        if (android.provider.Settings.System.canWrite(getApplication()))
            android.provider.Settings.System.getInt(getApplication<Application>().contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS, 128) * 100 / 255
        else settings.getInt("brightness", 70)

    private fun readVolume(): Int {
        val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) * 100 / max
    }

    private fun setBrightness(p: Int) {
        val v = p.coerceIn(5, 100)
        if (systemBrightness) runCatching {
            val cr = getApplication<Application>().contentResolver
            android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS, v * 255 / 100)
        }
        settings.edit().putInt("brightness", v).apply()
        _brightness.value = v
    }

    private fun setVolume(p: Int) {
        val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        runCatching { audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, (p.coerceIn(0, 100) * max + 50) / 100, 0) }
        _volume.value = readVolume()
    }

    /** Fresh values when the quick panel opens (changed elsewhere meanwhile). */
    fun refreshQuick() { wifi.refresh(); _volume.value = readVolume(); _brightness.value = readBrightness() }

    /** A finger on a shade slider: set the level directly. */
    fun setLevel(row: io.github.sirruf.ember.app.ShadeRow, percent: Int) = when (row) {
        io.github.sirruf.ember.app.ShadeRow.Brightness -> setBrightness(percent.coerceIn(5, 100))
        io.github.sirruf.ember.app.ShadeRow.Volume -> setVolume(percent.coerceIn(0, 100))
        else -> Unit
    }

    /** Wi-Fi takes a moment to go on or off: the panel shows it as it does. */
    private fun wifiSettles() { viewModelScope.launch { repeat(8) { wifi.refresh(); kotlinx.coroutines.delay(500) } } }

    /** −/+ by touch: 10 % brightness, one volume step. */
    fun adjust(row: io.github.sirruf.ember.app.ShadeRow, delta: Int) = when (row) {
        io.github.sirruf.ember.app.ShadeRow.Brightness -> setBrightness(_brightness.value + 10 * delta)
        io.github.sirruf.ember.app.ShadeRow.Volume -> {
            val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            setVolume(_volume.value + delta * 100 / max + delta)
        }
        io.github.sirruf.ember.app.ShadeRow.Wifi -> {
            wifi.refresh()
            val on = wifi.state.value.enabled
            val want = when { delta > 0 -> true; delta < 0 -> false; else -> !on }
            if (want != on) { wifi.setEnabled(want); wifiSettles() } else Unit
        }
        io.github.sirruf.ember.app.ShadeRow.Offline -> {
            val want = !io.github.sirruf.ember.admin.Offline.on.value
            val all = io.github.sirruf.ember.admin.Offline.set(getApplication(), want)
            wifiSettles()
            dispatch(UiEvent.Note(t(if (!all) "shade.offline.data" else if (want) "shade.offline.on" else "shade.offline.off")), quiet = true)
        }
        io.github.sirruf.ember.app.ShadeRow.Log, io.github.sirruf.ember.app.ShadeRow.Sleep -> Unit
    }

    // Alarm ringing: label of the one ringing now (null — quiet).
    private val _ringing = MutableStateFlow<String?>(null)
    val ringing: StateFlow<String?> = _ringing.asStateFlow()
    private var ringtone: android.media.Ringtone? = null
    private var ringStop: kotlinx.coroutines.Job? = null

    /** "alarm", "timer" or "reminder" — what is ringing now. */
    var ringKind: String = "alarm"
        private set

    /** What rings now (for snooze and the auto-repeat). */
    private var rang: io.github.sirruf.ember.tools.Alarm? = null

    /** Alarms that rang out unanswered (after three auto-repeats): the home shows «пропущен» until the Alarms screen is opened. */
    private val _missed = MutableStateFlow<List<String>>(emptyList())
    val missed: StateFlow<List<String>> = _missed.asStateFlow()
    fun missedSeen() { _missed.value = emptyList() }

    /** Side button down: the pre-roll hears from now (not while the dictaphone holds the mic or the keyboard is typing). */
    fun preArm() {
        if (io.github.sirruf.ember.recorder.Recorder.live.value != null || _state.value.listen != null) return
        if (getApplication<Application>().checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        speech.preArm()
    }
    /** Side button up: a pre-roll nobody took (a press) is dropped. */
    fun disarm() = speech.disarm()
    private var lastWheelAt = 0L
    private var lastWheel: io.github.sirruf.ember.input.R1Event? = null
    /** Clicks one way without a pause. */
    private var wheelStreak = 0

    // A missed alarm is a pinned row on the home until the alarms are opened.
    init {
        viewModelScope.launch { missed.map { it.isNotEmpty() }.distinctUntilChanged().collect { dispatch(UiEvent.MissedOn(it), quiet = true) } }
    }

    fun ring(id: Int, label: String?, kind: String? = null) {
        ringKind = kind ?: "alarm"
        io.github.sirruf.ember.radio.RadioPlayer.stop()
        rang = io.github.sirruf.ember.tools.Alarms.fired(getApplication(), id)
        _ringing.value = label?.takeIf { it.isNotBlank() } ?: ""
        dispatch(UiEvent.Ring, quiet = true)
        ringtone?.stop()
        // Our own «terminal» alarm and timer sounds (res/raw), on the alarm stream: they ring with interface sounds off.
        val uri = io.github.sirruf.ember.audio.Sfx.ringUri(getApplication(), ringKind)
        ringtone = runCatching {
            android.media.RingtoneManager.getRingtone(getApplication(), uri)?.apply {
                audioAttributes = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build()
                isLooping = true
                play()
            }
        }.getOrNull()
        runCatching {
            getApplication<Application>().getSystemService(android.os.Vibrator::class.java)
                ?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0))
        }
        ringStop?.cancel()
        // Not answered in 2 min: again in 10 min, three times; then it is «пропущен».
        ringStop = viewModelScope.launch {
            kotlinx.coroutines.delay(120_000)
            val r = rang
            if (r != null && r.snoozes < 3) snoozeRing(auto = true)
            else {
                stopRing()
                val what = r?.let { hmOf(it.at) + (it.label.takeIf { l -> l.isNotBlank() }?.let { l -> " · $l" } ?: "") } ?: ""
                _missed.update { it + what }
                dispatch(UiEvent.Note(t("alarm.missed", "what" to what), log = true))
            }
        }
    }

    private fun hmOf(at: Long) = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalTime().toString().take(5)

    /** The wheel while it rings: an alarm or a reminder again in 10 min, a timer one more minute. */
    fun snoozeRing(auto: Boolean = false) {
        val r = rang ?: return stopRing()
        val min = if (r.timer) 1 else 10
        val a = io.github.sirruf.ember.tools.Alarms.snooze(getApplication(), r, min)
        stopRing()
        dispatch(UiEvent.Note(if (r.timer) t("alarm.plusMin") else t("alarm.snoozed", "time" to hmOf(a.at)), log = auto))
    }

    fun stopRing() {
        rang = null
        ringtone?.stop(); ringtone = null
        runCatching { getApplication<Application>().getSystemService(android.os.Vibrator::class.java)?.cancel() }
        ringStop?.cancel()
        _ringing.value = null
    }

    private var compacting = false

    /** The assistant's delete waiting for the press (tool name, its arguments). */
    private var pendingTool: Pair<String, org.json.JSONObject>? = null
    private var askExpiry: kotlinx.coroutines.Job? = null

    /**
     * A plain command ([io.github.sirruf.ember.tools.Commands]) without the server: what to answer, and the tool's call and
     * result for the history, as if the model had asked for it. Null — not a command, or it did not work out: the server's turn.
     */
    private suspend fun runHere(text: String, turn: Int): Pair<String, List<ChatMsg>>? {
        val app = getApplication<Application>()
        val now = java.time.LocalDateTime.now()
        val hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        fun day(d: java.time.LocalDate) = if (d == now.toLocalDate()) t("common.today") else t("common.tomorrow")
        val args = org.json.JSONObject()
        val playing = io.github.sirruf.ember.ui.Playback.sounding()
        // The answer is written after the tool has run: the volume and the station are known only then.
        val (tool, say) = when (val c = io.github.sirruf.ember.tools.Commands.parse(text) ?: return null) {
            is io.github.sirruf.ember.tools.Command.Alarm -> {
                if (!io.github.sirruf.ember.tools.Commands.fits(c, now)) return null
                args.put("time", c.time.format(hm))
                "set_alarm" to { t("cmd.alarm", "day" to day(io.github.sirruf.ember.tools.DeviceTools.nextAt(now, c.time).toLocalDate()), "hm" to c.time.format(hm)) }
            }
            is io.github.sirruf.ember.tools.Command.Timer -> {
                args.put("minutes", c.seconds / 60).put("seconds", c.seconds % 60)
                val long = listOf(c.seconds / 3600 to "cmd.h", c.seconds / 60 % 60 to "cmd.m", c.seconds % 60 to "cmd.s").filter { it.first > 0 }.joinToString(" ") { (n, k) -> t(k, "n" to n) }
                "set_timer" to { t("cmd.timer", "long" to long, "hm" to now.plusSeconds(c.seconds.toLong()).format(hm)) }
            }
            is io.github.sirruf.ember.tools.Command.Remind -> {
                args.put("text", c.text)
                if (c.minutes > 0) args.put("in_minutes", c.minutes) else args.put("time", c.time!!.format(hm))
                if (c.day == 1) args.put("in_days", 1)
                val at = io.github.sirruf.ember.tools.DeviceTools.reminderAt(now, c.minutes, if (c.day == 1) 1 else 0, null, c.time?.format(hm)).getOrNull() ?: return null
                if (c.day == 0 && at.toLocalDate() != now.toLocalDate()) return null
                "set_reminder" to { t("cmd.remind", "day" to day(at.toLocalDate()), "hm" to at.format(hm), "text" to c.text) }
            }
            is io.github.sirruf.ember.tools.Command.Note -> { args.put("text", c.text); "note_save" to { t("cmd.note", "text" to c.text) } }
            io.github.sirruf.ember.tools.Command.Radio -> {
                if (io.github.sirruf.ember.radio.RadioPlayer.state.value.station == null) return null
                if (app.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork == null) return t("cmd.radio_offline") to emptyList()
                "radio_play" to { t("cmd.radio", "name" to (io.github.sirruf.ember.radio.RadioPlayer.state.value.station?.name ?: "")) }
            }
            is io.github.sirruf.ember.tools.Command.Stop -> {
                if (playing == null) return if (c.bare) null else t("cmd.silent") to emptyList()
                io.github.sirruf.ember.ui.Playback.set(false)
                return t("cmd.stopped") to emptyList()
            }
            is io.github.sirruf.ember.tools.Command.Volume -> {
                args.put("percent", c.to ?: (readVolume() + c.by).coerceIn(0, 100))
                "set_volume" to { t("cmd.volume", "n" to _volume.value) }
            }
            is io.github.sirruf.ember.tools.Command.Clock -> return (if (c.date) now.format(java.time.format.DateTimeFormatter.ofPattern(t("cmd.date"), io.github.sirruf.ember.ui.I18n.lang.locale)).replaceFirstChar { it.uppercase() } + "."
                else t("cmd.time", "hm" to now.format(hm))) to emptyList()
        }
        val out = io.github.sirruf.ember.tools.DeviceTools.run(app, tool, args, now, radio = radioTools)
        if (out.startsWith(t("devicetools.error").trim())) return null
        io.github.sirruf.ember.ui.Playback.sounding()?.let { if (it != playing) dispatch(UiEvent.VoicePlays(turn), quiet = true) }
        val call = org.json.JSONObject().put("role", "assistant").put("content", "").put("tool_calls",
            org.json.JSONArray().put(org.json.JSONObject().put("function", org.json.JSONObject().put("name", tool).put("arguments", args))))
        val result = org.json.JSONObject().put("role", "tool").put("tool_name", tool).put("content", out)
        return say() to listOf(call, result).map { ChatMsg(false, "", api = it.toString(), hidden = true) }
    }

    /** A dangerous tool's question for the person, or null when the tool may just run. */
    private fun toolQuestion(n: String, a: org.json.JSONObject): String? = when (n) {
        "cancel_alarm" -> a.optString("time").trim().let { w -> if (w.equals("all", true) || w == "все") t("tool.ask.alarmsAll") else t("tool.ask.alarm", "what" to w.ifBlank { "?" }) }
        "memory_forget" -> t("tool.ask.memory", "what" to a.optString("about").take(60))
        "place_delete" -> t("tool.ask.place", "what" to a.optString("which").take(60))
        in io.github.sirruf.ember.tools.PhoneTools.CONFIRM -> io.github.sirruf.ember.tools.PhoneTools.ask(getApplication(), n, a).first
        "note_delete" -> t("tool.ask.note", "what" to (io.github.sirruf.ember.tools.Notes.all(getApplication()).firstOrNull { it.id == a.optInt("id", -1) }?.text?.take(40) ?: "#" + a.optInt("id", -1)))
        else -> null
    }

    /** The press said yes (the tool runs now, its line goes to the chat) or the wheel said no. */
    private fun answerTool(yes: Boolean) {
        val (n, a) = pendingTool ?: return
        pendingTool = null
        askExpiry?.cancel()
        if (!yes) return
        viewModelScope.launch {
            val out = io.github.sirruf.ember.tools.DeviceTools.run(getApplication(), n, a, radio = radioTools, mesh = meshLink, podcasts = podcastSource, apps = appHub)
            val mark = when (n) { "cancel_alarm" -> "alarm"; "memory_forget" -> "memory"; "place_delete" -> "geo"; "sms_send" -> "sms"; "call" -> "phone"; else -> "note" }
            dispatch(UiEvent.ChatAdd(ChatMsg(false, io.github.sirruf.ember.ui.noteLine(mark, out), note = true)))
            dispatch(UiEvent.Note(out.substringBefore(", id ").uppercase().take(60)))
        }
    }

    /**
     * A long chat shrinks by itself: everything but the last dozen entries goes to the server, comes back as a
     * summary (kept and sent with every question) and facts (added to the memory). On failure nothing changes.
     */
    private fun compactIfLong() {
        val chat = _state.value.chat
        if (compacting || chat.size <= 40) return
        val cut = (chat.size - 14 until chat.size).firstOrNull { chat[it].mine } ?: return
        val old = chat.subList(0, cut).toList()
        compacting = true
        viewModelScope.launch {
            runCatching {
                val msgs = old.filterNot { it.note && it.api == null }.map { m ->
                    m.api?.let { org.json.JSONObject(it) }
                        ?: org.json.JSONObject().put("role", if (m.mine) "user" else "assistant")
                            .put("content", (if (m.photo != null) "[фото] " else "") + m.text.ifBlank { "…" })
                }.dropWhile { it.optString("role") != "user" }
                val memory = io.github.sirruf.ember.tools.Memory.all(getApplication())
                val (summary, facts) = client.compact(msgs, memory, _state.value.chatSummary)
                val added = io.github.sirruf.ember.tools.Memory.add(getApplication(), facts)
                val note = io.github.sirruf.ember.ui.noteLine("memory", "") + t("mainviewmodel.earlier_messages_compacted") +
                    if (added.isEmpty()) "" else t("mainviewmodel.remembered") + added.joinToString("; ")
                dispatch(UiEvent.ChatCompacted(cut, old.first(), summary, note))
            }
            compacting = false
        }
    }

    private val photoCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Camera JPEG → upright, at most 1024 px, JPEG 80, base64 (~150–250 KB). */
    private suspend fun photoB64(path: String): String? = photoCache[path] ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1024) sample *= 2
            var bmp = android.graphics.BitmapFactory.decodeFile(path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })!!
            val scale = 1024f / maxOf(bmp.width, bmp.height)
            val rot = when (android.media.ExifInterface(path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            val m = android.graphics.Matrix().apply { if (scale < 1f) postScale(scale, scale); postRotate(rot) }
            bmp = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
            java.util.Base64.getEncoder().encodeToString(out.toByteArray())
        }.getOrNull()?.also { photoCache[path] = it }
    }

    /** A question that waited offline: the model hears how long, and that times must be asked about, not acted on. */
    private fun lateNote(min: Int) = "[Вопрос задан $min мин назад, без связи. Если он про время (будильник, таймер, напоминание, «через N минут») — " +
        "не выполняй, сначала уточни у человека.] "

    private fun chatError(e: Throwable): String = when {
        e is io.github.sirruf.ember.net.HttpError && e.message?.contains("chat_unavailable") == true -> t("mainviewmodel.chat_is_not_set")
        e is io.github.sirruf.ember.net.HttpError && e.code == "not_paired" -> t("common.not_paired")
        e is io.github.sirruf.ember.net.HttpError && e.code == "chat_failed" -> t("mainviewmodel.the_model_failed_try")
        e is io.github.sirruf.ember.net.HttpError && e.status > 0 -> t("mainviewmodel.server_error") + " ${e.status} ${e.code}"
        e is java.net.SocketTimeoutException -> t("mainviewmodel.server_timed_out")
        e is java.io.IOException -> t("common.offline")
        else -> e.message?.take(40) ?: e.javaClass.simpleName
    }

    /** What is open, in words, for the assistant ([io.github.sirruf.ember.tools.ScreenNow]). */
    private fun screenNow(): String {
        val app = getApplication<Application>()
        val now = java.time.LocalDateTime.now()
        return io.github.sirruf.ember.tools.ScreenNow.line(_state.value, io.github.sirruf.ember.tools.ScreenData(
            note = { id -> io.github.sirruf.ember.tools.Notes.all(app).firstOrNull { it.id == id } },
            recording = { io.github.sirruf.ember.recorder.Recordings.get(it) },
            alarm = { id -> io.github.sirruf.ember.tools.Alarms.list(app).firstOrNull { it.id == id }?.let { io.github.sirruf.ember.tools.DeviceTools.describe(it, now, java.time.ZoneId.systemDefault()) } },
            radio = io.github.sirruf.ember.radio.RadioPlayer.state.value, pod = io.github.sirruf.ember.podcast.PodcastPlayer.state.value, focus = io.github.sirruf.ember.focus.Focus.state.value))
    }

    /** Emulator only: the voice panel with a question and its answer, to see it without the server. */
    fun demoVoice(q: String, a: String, plays: Boolean) = _state.update {
        it.copy(voice = true, voiceFull = false, voicePlays = plays, voiceStart = if (it.voice) it.voiceStart else it.chat.size, chat = it.chat + ChatMsg(true, q) + ChatMsg(false, a))
    }

    /** Bumped to show the boot screen again (a debug intent, see MainActivity.onNewIntent). */
    val bootReplay = MutableStateFlow(0)

    /** [quiet]: the caller plays its own sound (low battery), so the event makes none. */
    fun dispatch(event: UiEvent, quiet: Boolean = false) {
        // While the R1 speaks, a key only stops it; holding stops it and starts listening right away.
        if (tts.speaking.value && event is UiEvent.Hw) {
            tts.stop()
            // SOS (three presses) always goes through: it must never be swallowed by the voice.
            if (event.event != io.github.sirruf.ember.input.R1Event.LongStart && event.event != io.github.sirruf.ember.input.R1Event.LongEnd &&
                event.event != io.github.sirruf.ember.input.R1Event.Triple) return
        }
        // The EMBER keyboard is open: the wheel, the button and back are its own.
        io.github.sirruf.ember.ui.Keys.session.value?.let { k -> if (event is UiEvent.Hw) { keyboardHw(k, event.event); return } }
        // The voice panel just closed: a press meant for it must not land on the screen under it.
        if (event is UiEvent.Hw && event.event == io.github.sirruf.ember.input.R1Event.Press && android.os.SystemClock.uptimeMillis() - voiceClosedAt < 300) return
        // The deck's seam: a fast spin stops there; only a click after a pause goes round.
        if (event is UiEvent.Hw && (event.event == io.github.sirruf.ember.input.R1Event.WheelUp || event.event == io.github.sirruf.ember.input.R1Event.WheelDown)) {
            val now = android.os.SystemClock.uptimeMillis()
            val fast = now - lastWheelAt < SEAM_PAUSE_MS
            lastWheelAt = now
            wheelStreak = if (fast && lastWheel == event.event) wheelStreak + 1 else 0
            lastWheel = event.event
            val s = _state.value
            if (fast && s.deckSeam != 0 && s.screen == Screen.Clock && !s.shade && !s.voice && s.player == SheetAt.Closed) return
        }
        var effects: List<Effect> = emptyList()
        var cue: Cue? = null
        val before = _state.value.chat
        _state.update { current ->
            var (next, fx) = reduce(current, event)
            if (event is UiEvent.Hw && (event.event == io.github.sirruf.ember.input.R1Event.WheelUp || event.event == io.github.sirruf.ember.input.R1Event.WheelDown))
                repeat(wheelRows(current, wheelStreak) - 1) { next = reduce(next, event).first }
            effects = fx
            cue = cueFor(current, next, event, fx)
            if (current.voice && !next.voice) voiceClosedAt = android.os.SystemClock.uptimeMillis()
            next
        }
        if (!quiet) io.github.sirruf.ember.audio.Sfx.play(cue)
        if (_state.value.chat !== before) saveChat(_state.value.chat)
        io.github.sirruf.ember.radio.RadioPlayer.duck(_state.value.listen is ListenPhase.Recording || tts.speaking.value)
        effects.forEach(::run)
    }

    private var dictJob: kotlinx.coroutines.Job? = null
    private val _sleep = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** «Погасить экран»: the activity darkens its window and lets the system sleep at once. */
    val sleep: kotlinx.coroutines.flow.SharedFlow<Unit> = _sleep
    private var voiceClosedAt = 0L

    /** Keys on the open keyboard: wheel — word or cursor, press — insert or enter, hold — dictate (password: show), back — close. */
    private fun keyboardHw(k: io.github.sirruf.ember.ui.KeySession, e: io.github.sirruf.ember.input.R1Event) {
        val sfx = io.github.sirruf.ember.audio.Sfx
        when (e) {
            io.github.sirruf.ember.input.R1Event.WheelUp -> { k.wheel(-1); sfx.play(Cue.Tick) }
            io.github.sirruf.ember.input.R1Event.WheelDown -> { k.wheel(1); sfx.play(Cue.Tick) }
            io.github.sirruf.ember.input.R1Event.Press -> sfx.play(if (k.press()) Cue.Select else Cue.Error)
            io.github.sirruf.ember.input.R1Event.Triple -> { // SOS from anywhere, the keyboard too
                if (k.dictating) { speech.cancel(); dictJob?.cancel() }
                io.github.sirruf.ember.ui.Keys.close(); dispatch(UiEvent.Hw(e))
            }
            io.github.sirruf.ember.input.R1Event.Back, io.github.sirruf.ember.input.R1Event.Double -> {
                if (k.dictating) { speech.cancel(); dictJob?.cancel() }
                io.github.sirruf.ember.ui.Keys.close(); sfx.play(Cue.Back)
            }
            io.github.sirruf.ember.input.R1Event.LongStart -> when {
                k.password -> k.show = true
                k.code -> Unit
                !dictation(k.base).here -> { sfx.play(Cue.Error); dispatch(UiEvent.Note(packLine())) }
                else -> {
                    dictJob?.cancel()
                    speech.begin()
                    k.dictStart(); sfx.play(Cue.ListenStart)
                    io.github.sirruf.ember.radio.RadioPlayer.duck(true)
                    dictJob = viewModelScope.launch {
                        try {
                            dictLang = dictation(k.base)
                            speech.listen().collect { u ->
                                when (u) {
                                    is SpeechUpdate.Partial -> k.dictText(u.text, false)
                                    is SpeechUpdate.Final -> { k.dictText(u.text, true); sfx.play(Cue.ListenEnd) }
                                    is SpeechUpdate.Failed -> { k.dictStop(); sfx.play(Cue.Error) }
                                }
                            }
                        } finally { dictLang = null; k.dictStop(); io.github.sirruf.ember.radio.RadioPlayer.duck(false) }
                    }
                }
            }
            io.github.sirruf.ember.input.R1Event.LongEnd -> if (k.password) k.show = false else if (k.dictating) speech.stop()
        }
    }

    /** The Latin layout is English, or Spanish for who speaks it. */
    private fun dictation(base: String) = SpeechLang.of(base).let { if (it == SpeechLang.En && _voiceLang.value == SpeechLang.Es) SpeechLang.Es else it }

    // The chat survives restarts and updates: the last conversation is kept on the device (only here).
    private fun saveChat(chat: List<ChatMsg>) {
        val arr = org.json.JSONArray()
        chat.takeLast(40).forEach {
            arr.put(org.json.JSONObject().put("m", it.mine).put("t", it.text).put("f", it.failed)
                .put("a", it.api).put("h", it.hidden).put("n", it.note).put("p", it.photo))
        }
        settings.edit().putString("chat", arr.toString()).putString("chat_summary", _state.value.chatSummary).apply()
    }

    private fun loadChat(): List<ChatMsg> = runCatching {
        val arr = org.json.JSONArray(settings.getString("chat", "[]"))
        (0 until arr.length()).map {
            arr.getJSONObject(it).let { o -> ChatMsg(o.getBoolean("m"), o.getString("t"), o.optBoolean("f"), o.optString("a").takeIf { a -> a.isNotEmpty() }, o.optBoolean("h"), o.optBoolean("n"), o.optString("p").takeIf { p -> p.isNotEmpty() && java.io.File(p).exists() }) }
        }.dropWhile { it.api != null } // a cut-off history must not start inside a tool exchange
    }.getOrDefault(emptyList())

    private fun run(effect: Effect) {
        when (effect) {
            Effect.StartListening -> {
                // One owner of the microphone: the dictaphone keeps it; the hold says so instead of fighting for it.
                if (io.github.sirruf.ember.recorder.Recorder.live.value != null) {
                    dispatch(UiEvent.SpeechFailed("busy"), quiet = true)
                    dispatch(UiEvent.Note(t("mic.busy")))
                    return
                }
                if (!_voiceLang.value.here) {
                    dispatch(UiEvent.SpeechFailed("busy"), quiet = true)
                    dispatch(UiEvent.Note(packLine()))
                    return
                }
                listenJob?.cancel()
                speech.begin()
                listenJob = viewModelScope.launch {
                    speech.listen().collect { u ->
                        when (u) {
                            is SpeechUpdate.Partial -> dispatch(UiEvent.SpeechPartial(u.text))
                            is SpeechUpdate.Final -> {
                                // A plain command runs here at once; only the person's own words (a note) are worth the server's cleaning.
                                val here = talks(_state.value) && io.github.sirruf.ember.tools.Commands.parse(u.text).let { it != null && it !is io.github.sirruf.ember.tools.Command.Note && it !is io.github.sirruf.ember.tools.Command.Remind }
                                val go = !here && _refineOnServer.value && _voiceLang.value != SpeechLang.Es && u.pcm != null && u.pcm.size >= 16_000 && client.pairing() != null
                                dispatch(UiEvent.SpeechFinal(u.text, refining = go && u.text.isNotBlank()))
                                if (go && u.text.isNotBlank()) refine(u.pcm!!)
                            }
                            is SpeechUpdate.Failed -> dispatch(UiEvent.SpeechFailed(u.reason))
                        }
                    }
                }
            }
            Effect.StopListening -> speech.stop()
            Effect.CancelListening -> {
                refineJob?.cancel()
                speech.cancel()
                listenJob?.cancel()
            }
            is Effect.Shade -> adjust(effect.row, effect.delta)
            Effect.PlayPause -> io.github.sirruf.ember.ui.Playback.set()
            is Effect.SaveNote -> io.github.sirruf.ember.tools.Notes.add(getApplication(), effect.text)
            is Effect.SaveContact -> viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val app = getApplication<android.app.Application>()
                io.github.sirruf.ember.contacts.Contacts.importAll(app, io.github.sirruf.ember.contacts.Contacts.parseQr(effect.raw))
            }
            Effect.Welcomed -> settings.edit().putBoolean("welcomed", true).apply()
            is Effect.MeshSend -> meshSend(effect.key, effect.text)
            is Effect.SmsSend -> viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                if (!io.github.sirruf.ember.sms.Sms.send(getApplication(), effect.address, effect.text.trim())) dispatch(UiEvent.Note(t("sms.send_failed")))
            }
            is Effect.Qr -> qrAct(effect.action)
            is Effect.Web -> webLogin(effect)
            is Effect.Flipper -> acc.flipper.key(effect.key, effect.long)
            // The row the press was on, on the page it was drawn for; gone — nothing happens.
            is Effect.RunRow -> io.github.sirruf.ember.ui.PageActions.run(effect.route, effect.id)
            is Effect.ToolAnswer -> answerTool(effect.yes)
            is Effect.SpeakLast -> tts.speak(effect.text)
            Effect.SleepNow -> _sleep.tryEmit(Unit)
            Effect.Sos -> sosStart()
            is Effect.Chat -> viewModelScope.launch {
                val asked = effect.history.lastOrNull { it.mine }
                if (effect.lateMin < 1 && asked != null && asked === effect.history.last() && asked.photo == null && asked.api == null)
                    runHere(asked.text, effect.turn)?.let { (say, done) -> dispatch(UiEvent.ChatReply(say, null, done, turn = effect.turn)); return@launch }
                val extra = mutableListOf<ChatMsg>()
                // What is open now; a question that waited for the link is about a screen long gone.
                val screen = if (effect.lateMin < 1) screenNow() else ""
                val r = runCatching {
                    // Only the tail goes up, starting at a question: the server keeps the last 40 anyway.
                    val tail = effect.history.takeLast(60).dropWhile { !it.mine }.ifEmpty { effect.history.takeLast(1) }
                        .let { t -> if (effect.lateMin < 1) t else t.mapIndexed { i, m -> if (i == t.indexOfLast { it.mine }) m.copy(text = lateNote(effect.lateMin) + m.text) else m } }
                    // Photos: only the two newest go as images (heavy), older ones as a note in the text.
                    val withImage = tail.filter { it.photo != null }.takeLast(2).toSet()
                    val msgs = tail.filterNot { it.note && it.api == null }.map { m ->
                        m.api?.let { org.json.JSONObject(it) }
                            ?: org.json.JSONObject().put("role", if (m.mine) "user" else "assistant").put("content", m.text).also { o ->
                                val img = if (m in withImage) m.photo?.let { photoB64(it) } else null
                                if (img != null) o.put("images", org.json.JSONArray().put(img))
                                else if (m.photo != null) o.put("content", "[фото] " + m.text)
                            }
                    }.toMutableList()
                    // The model may ask the device for tools a few times before it answers.
                    repeat(4) {
                        val res = client.chat(msgs, io.github.sirruf.ember.tools.Memory.all(getApplication()), _state.value.chatSummary,
                            io.github.sirruf.ember.tools.DeviceTools.run(getApplication(), "list_alarms", org.json.JSONObject()),
                            screen = screen, features = listOf("podcast", "apps", "map3") + listOfNotNull("mesh".takeIf { io.github.sirruf.ember.accessory.AccKind.Mesh in acc.state.value.kinds },
                                "flipper".takeIf { io.github.sirruf.ember.accessory.AccKind.Flipper in acc.state.value.kinds },
                                "sms".takeIf { io.github.sirruf.ember.sms.Sms.isDefault(getApplication()) },
                                "calls".takeIf { io.github.sirruf.ember.phone.Voice.can.value },
                                "location".takeIf { geoForAssistant(getApplication()) && getApplication<Application>().checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED }))
                        res.notes.forEach { extra += ChatMsg(false, it, note = true) }
                        res.serverMessages.forEach { m -> msgs += m; extra += ChatMsg(false, "", api = m.toString(), hidden = true) }
                        if (res.calls.isEmpty()) return@runCatching res.text ?: error("empty")
                        val calls = org.json.JSONArray()
                        res.calls.forEach { (n, a) -> calls.put(org.json.JSONObject().put("function", org.json.JSONObject().put("name", n).put("arguments", a))) }
                        val callMsg = org.json.JSONObject().put("role", "assistant").put("content", "").put("tool_calls", calls)
                        msgs += callMsg
                        extra += ChatMsg(false, "", api = callMsg.toString(), hidden = true)
                        var look: String? = null
                        res.calls.forEach { (n, a) ->
                            // Deleting waits for the person's press: one point of confirmation, wherever the delete comes from.
                            val ask = toolQuestion(n, a)
                            var out = if (ask != null) {
                                pendingTool = n to a
                                dispatch(UiEvent.ToolAsk(ask), quiet = true)
                                askExpiry?.cancel()
                                askExpiry = viewModelScope.launch { kotlinx.coroutines.delay(60_000); if (pendingTool?.first == n) { pendingTool = null; dispatch(UiEvent.ToolAsk(null), quiet = true) } }
                                "ещё не сделано: на экране R1 вопрос «$ask», человек подтвердит нажатием кнопки (или откажется колесом). Не вызывай снова; коротко скажи, что нужно нажать кнопку."
                            } else if (n in io.github.sirruf.ember.tools.PhoneTools.CONFIRM) {
                                // Not sendable as asked (no such person, no text, no calls): the reason, nothing waits.
                                io.github.sirruf.ember.tools.PhoneTools.ask(getApplication(), n, a).second ?: "ошибка: не выполнено"
                            } else {
                                val was = io.github.sirruf.ember.ui.Playback.sounding()
                                io.github.sirruf.ember.tools.DeviceTools.run(getApplication(), n, a, radio = radioTools, mesh = meshLink, podcasts = podcastSource, apps = appHub).also {
                                    val on = io.github.sirruf.ember.ui.Playback.sounding()
                                    if (on != null && on != was) dispatch(UiEvent.VoicePlays(effect.turn), quiet = true)
                                }
                            }
                            if (out.startsWith(io.github.sirruf.ember.tools.AppTools.PHOTO)) { look = out.removePrefix(io.github.sirruf.ember.tools.AppTools.PHOTO); out = "снимок пришлю следующим сообщением" }
                            val toolMsg = org.json.JSONObject().put("role", "tool").put("tool_name", n).put("content", out)
                            msgs += toolMsg
                            val mark = when {
                                n == "set_reminder" -> "reminder"
                                n in setOf("set_alarm", "cancel_alarm", "set_timer") -> "alarm"
                                n == "radio_record_at" || n == "radio_record_cancel" -> "rec"
                                n.startsWith("radio_") || n == "set_volume" -> "radio"
                                n == "memory_save" || n == "memory_forget" -> "memory"
                                n.startsWith("mesh_") -> "mesh"
                                n.startsWith("podcast_") && n !in setOf("podcast_search", "podcast_episodes", "podcast_status") -> "podcast"
                                n == "rec_start" || n == "rec_stop" || (n == "stream_record" && a.optString("action") != "status") -> "rec"
                                n == "focus_start" || n == "focus_control" -> "focus"
                                n in setOf("set_brightness", "ui_sounds", "open_app") || (n in setOf("wifi", "bluetooth") && a.has("on")) -> "system"
                                n == "qr_read" -> "qr"
                                n == "device_location" -> "geo"
                                n == "contact_add" -> "contact"
                                n == "map_show" || n == "map_route" || n == "place_save" || n == "place_delete" -> "geo"
                                else -> null
                            }
                            extra += ChatMsg(false, mark?.let { io.github.sirruf.ember.ui.noteLine(it, out) } ?: out, api = toolMsg.toString(), hidden = mark == null, note = mark != null)
                        }
                        // photo_look: the photo goes as the next message; the server takes two images at most, so older ones go as text.
                        look?.let { path -> photoB64(path)?.let { img ->
                            msgs.filter { it.has("images") }.dropLast(1).forEach { it.remove("images"); it.put("content", "[фото] " + it.optString("content")) }
                            val m = org.json.JSONObject().put("role", "user").put("content", "Снимок из галереи").put("images", org.json.JSONArray().put(img))
                            msgs += m
                            // Kept as the photo's path, not its bytes: later turns send it again only while it is among the two newest.
                            extra += ChatMsg(true, "Снимок из галереи", photo = path, hidden = true)
                        } }
                    }
                    error("too many tool calls")
                }
                val err = r.exceptionOrNull()
                // No link at all (not a slow or failing server): the question waits and goes when the link is back.
                if (err is java.io.IOException && err !is java.net.SocketTimeoutException && extra.isEmpty())
                    dispatch(UiEvent.ChatQueued(effect.turn, System.currentTimeMillis()))
                else dispatch(UiEvent.ChatReply(r.getOrNull(), err?.let { chatError(it) }, extra, turn = effect.turn))
                if (r.isSuccess) compactIfLong()
            }
            is Effect.Speak -> if (speakAnswers(getApplication())) tts.speak(effect.text)
        }
    }


    /** Text into a MESH conversation; too long (over 200 bytes) or no link — a flash. */
    fun meshSend(key: String, text: String) {
        val t = text.trim()
        when {
            t.toByteArray().size > io.github.sirruf.ember.mesh.MeshClient.MAX_BYTES -> dispatch(UiEvent.Note(t("mainviewmodel.over_200_bytes_shorten")))
            acc.state.value.of(io.github.sirruf.ember.accessory.AccKind.Mesh)?.let { acc.state.value.linkOf(it) } != io.github.sirruf.ember.accessory.AccLink.On ->
                dispatch(UiEvent.Note(t("mainviewmodel.node_not_linked")))
            acc.mesh.sendText(key, t) -> dispatch(UiEvent.Note(t("mainviewmodel.sent_to") + acc.mesh.state.value.title(key).uppercase()))
            else -> dispatch(UiEvent.Note(t("mainviewmodel.not_sent")))
        }
    }

    /** Where the R1 is: a fix from the last 10 minutes, else a fresh GPS one (up to [waitMs]); null — none. */
    @android.annotation.SuppressLint("MissingPermission")
    suspend fun location(waitMs: Long = 30_000): android.location.Location? {
        val app = getApplication<Application>()
        if (app.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return null
        val lm = app.getSystemService(android.location.LocationManager::class.java)
        listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 10 * 60_000 }.maxByOrNull { it.time }?.let { return it }
        val got = kotlinx.coroutines.CompletableDeferred<android.location.Location?>()
        val cancel = android.os.CancellationSignal()
        runCatching { lm.getCurrentLocation(android.location.LocationManager.GPS_PROVIDER, cancel, app.mainExecutor) { got.complete(it) } }
            .onFailure { return null }
        return kotlinx.coroutines.withTimeoutOrNull(waitMs) { got.await() }.also { if (it == null) cancel.cancel() }
    }

    /** My position into MESH. */
    fun meshPosition() {
        viewModelScope.launch {
            if (getApplication<Application>().checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                return@launch dispatch(UiEvent.Note(t("mainviewmodel.no_gps_access")))
            dispatch(UiEvent.Note(t("mainviewmodel.getting_position")))
            val l = location() ?: return@launch dispatch(UiEvent.Note(t("common.no_gps_fix_go")))
            val ok = acc.mesh.sendPosition(l.latitude, l.longitude, if (l.hasAltitude()) l.altitude.toInt() else null)
            dispatch(UiEvent.Note(if (ok) t("mainviewmodel.position_sent") else t("mainviewmodel.node_not_linked")))
        }
    }

    /** Lights the screen for a few seconds (a MESH message); the system's sleep timer takes over after. */
    private val _smsUnread = MutableStateFlow(0)
    /** Unread texts, for the home row. */
    val smsUnread: StateFlow<Int> = _smsUnread

    /**
     * Messages and calls: a text that came is a note (opens its conversation) and a sound, unless that conversation
     * is open; a call brings its screen over everything and takes it away when it ends; a missed one is a note.
     */
    private fun phoneStart() {
        val app = getApplication<android.app.Application>()
        io.github.sirruf.ember.sms.Sms.watch(app)
        io.github.sirruf.ember.phone.Voice.start(app)
        viewModelScope.launch {
            io.github.sirruf.ember.sms.Sms.version.collect { _smsUnread.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { io.github.sirruf.ember.sms.Sms.unread(app) } }
        }
        viewModelScope.launch { io.github.sirruf.ember.sms.Sms.notes.collect { dispatch(UiEvent.Note(it, log = true)) } }
        viewModelScope.launch {
            io.github.sirruf.ember.sms.Sms.incoming.collect { m ->
                val st = _state.value
                val open = st.screen == Screen.Sms && (st.sms as? io.github.sirruf.ember.app.SmsView.Chat)?.address?.let { io.github.sirruf.ember.sms.Sms.sameNumber(it, m.address) } == true
                val who = io.github.sirruf.ember.contacts.Contacts.nameFor(app, m.address)
                if (!io.github.sirruf.ember.focus.Focus.state.value.quiet && st.screen !is Screen.Call) { wakeScreen(); io.github.sirruf.ember.audio.Sfx.play(Cue.Notify, force = true) }
                dispatch(UiEvent.Note("✉ $who: ${m.body.replace('\n', ' ').take(60)}", log = true, mesh = "sms:" + m.address, pop = !open), quiet = open)
            }
        }
        viewModelScope.launch {
            io.github.sirruf.ember.phone.Calls.now.collect { c ->
                val on = _state.value.screen is Screen.Call
                if (c != null && !on) { wakeScreen(); dispatch(UiEvent.CallShow, quiet = true) }
                if (c == null && on) dispatch(UiEvent.CallGone, quiet = true)
            }
        }
        // Contacts the owner page left on the server: taken when there, every 10 minutes.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val prefs = app.getSharedPreferences("contacts", android.content.Context.MODE_PRIVATE)
            while (true) {
                runCatching {
                    val have = prefs.getString("have", "").orEmpty()
                    val r = client.signed("GET", "/v1/contacts" + if (have.isNotEmpty()) "?have=$have" else "")
                    val id = r.optString("id").takeIf { r.has("id") && !r.isNull("id") }
                    val vcf = r.optString("vcf").takeIf { r.has("vcf") }
                    if (id != null && vcf != null) {
                        val n = io.github.sirruf.ember.contacts.Contacts.import(app, vcf)
                        prefs.edit().putString("have", id).apply()
                        client.signed("POST", "/v1/contacts/taken", org.json.JSONObject().put("id", id))
                        dispatch(UiEvent.Note(t("contacts.imported", "n" to n), log = true))
                    }
                }
                kotlinx.coroutines.delay(10 * 60_000L)
            }
        }
        viewModelScope.launch {
            io.github.sirruf.ember.phone.Calls.ended.collect { e ->
                if (e.missed) dispatch(UiEvent.Note("☏ " + t("call.missed", "who" to if (e.number.isBlank()) "?" else io.github.sirruf.ember.contacts.Contacts.nameFor(app, e.number)),
                    log = true, mesh = e.number.takeIf { it.isNotBlank() }?.let { "sms:$it" }))
            }
        }
    }

    private fun wakeScreen() {
        val pm = getApplication<Application>().getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        if (pm.isInteractive) return
        @Suppress("DEPRECATION")
        pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP or android.os.PowerManager.ON_AFTER_RELEASE,
            "ember:mesh").acquire(8_000)
    }

    // ---- MESH SOS ----

    /** A running SOS: since when, how many times it went out. */
    data class SosRun(val since: Long, val sent: Int = 0, val last: Long = 0)
    private var sosJob: Job? = null

    /**
     * Status to every channel of the node at once (with the last known position, if any), the position after it when
     * the GPS gets one; again every 5 min, until an answer or [sosStop]. The status says what really happened:
     * handed to the node, or not sent (no node, refused) — then it tries again in 30 s.
     */
    fun sosStart() {
        if (_sos.value != null) return
        _sos.value = SosRun(System.currentTimeMillis())
        sfxCue(Cue.Error)
        sosJob = viewModelScope.launch {
            while (true) {
                val node = acc.state.value.of(io.github.sirruf.ember.accessory.AccKind.Mesh)
                val linked = node != null && acc.state.value.linkOf(node) == io.github.sirruf.ember.accessory.AccLink.On
                var sent = false
                if (linked) {
                    // The first signal does not wait for the GPS: a recent fix if there is one, else none.
                    val quick = location(0)
                    val mesh = acc.mesh.state.value
                    val name = mesh.me?.longName?.ifBlank { null } ?: mesh.me?.label ?: "R1"
                    val text = io.github.sirruf.ember.mesh.Sos.text(name, quick?.latitude, quick?.longitude,
                        quick?.takeIf { it.hasAccuracy() }?.accuracy?.toInt(), battery.state.value?.percent, System.currentTimeMillis())
                    sent = io.github.sirruf.ember.mesh.Sos.targets(mesh).map { acc.mesh.sendText(it, text) }.any { it }
                    if (sent) {
                        _sos.update { it?.copy(sent = it.sent + 1, last = System.currentTimeMillis()) }
                        dispatch(UiEvent.Note(log = true, text = t("sos.handed", "n" to (_sos.value?.sent ?: 1))))
                        // The position follows as soon as there is one.
                        val l = quick ?: location(60_000)
                        l?.let { acc.mesh.sendPosition(it.latitude, it.longitude, if (it.hasAltitude()) it.altitude.toInt() else null) }
                    } else dispatch(UiEvent.Note(log = true, text = t("sos.notSent")))
                } else dispatch(UiEvent.Note(log = true, text = t("sos.noNode")))
                kotlinx.coroutines.delay(if (sent) io.github.sirruf.ember.mesh.Sos.REPEAT_MS else 30_000)
            }
        }
    }

    /** The SOS stopped by hand: if it went out, the same channels get «ложная тревога». */
    fun sosCancel() {
        val run = _sos.value ?: return
        sosStop(t("sos.stopped"))
        if (run.sent == 0) return
        viewModelScope.launch {
            val mesh = acc.mesh.state.value
            val text = io.github.sirruf.ember.mesh.Sos.falseText(mesh.me?.longName?.ifBlank { null } ?: mesh.me?.label ?: "R1", System.currentTimeMillis())
            val ok = io.github.sirruf.ember.mesh.Sos.targets(mesh).map { acc.mesh.sendText(it, text) }.any { it }
            dispatch(UiEvent.Note(log = true, text = if (ok) t("sos.false.handed")
                else t("sos.false.notSent")))
        }
    }

    /** «Я в порядке»: the same channels as an SOS, with the position; a running SOS stops (the all-clear). */
    fun okSend() = viewModelScope.launch {
        val node = acc.state.value.of(io.github.sirruf.ember.accessory.AccKind.Mesh)
        if (node == null || acc.state.value.linkOf(node) != io.github.sirruf.ember.accessory.AccLink.On)
            return@launch dispatch(UiEvent.Note(t("mainviewmodel.node_not_linked")))
        dispatch(UiEvent.Note(t("mainviewmodel.getting_position")))
        val l = location(15_000)
        val mesh = acc.mesh.state.value
        val text = io.github.sirruf.ember.mesh.Sos.okText(mesh.me?.longName?.ifBlank { null } ?: mesh.me?.label ?: "R1", l?.latitude, l?.longitude,
            l?.takeIf { it.hasAccuracy() }?.accuracy?.toInt(), battery.state.value?.percent, System.currentTimeMillis())
        val ok = io.github.sirruf.ember.mesh.Sos.targets(mesh).map { acc.mesh.sendText(it, text) }.any { it }
        l?.let { acc.mesh.sendPosition(it.latitude, it.longitude, if (it.hasAltitude()) it.altitude.toInt() else null) }
        if (_sos.value != null) sosStop(t("mainviewmodel.sos_off_im_ok"))
        else dispatch(UiEvent.Note(if (ok) t("mainviewmodel.im_ok_sent") else t("mainviewmodel.not_sent"), log = ok))
    }

    /** The owner page's sign-in: only of the server this R1 is paired with. */
    private fun webLogin(e: Effect.Web) = viewModelScope.launch {
        val p = client.pairing()
        val ask = when {
            p == null -> WebAsk.Failed(t("weblogin.unpaired"))
            p.url.trimEnd('/') != e.base -> WebAsk.Failed(t("weblogin.other", "host" to p.url.substringAfter("://")))
            else -> try {
                if (e.ok == null) client.webLogin(e.id) else { client.webAnswer(e.id, e.ok); null }
            } catch (x: HttpError) {
                WebAsk.Failed(if (x.code == "login_gone") t("weblogin.gone") else t("mainviewmodel.server", "code" to x.code))
            } catch (x: Exception) {
                WebAsk.Failed(t("mainviewmodel.cant_reach", "https" to e.base.substringAfter("://")))
            }
        }
        if (e.ok != false) dispatch(UiEvent.WebAsked(e.id, ask))
    }

    private fun qrAct(a: io.github.sirruf.ember.qr.QrAction) {
        when (a) {
            is io.github.sirruf.ember.qr.QrAction.Wifi -> { wifi.connect(a.c); dispatch(UiEvent.Note(t("mainviewmodel.wi_fi_joining", "ssid" to a.c.ssid), log = true)) }
            is io.github.sirruf.ember.qr.QrAction.MeshChannels -> {
                val added = if (state.value.meshBlock != null) null else acc.mesh.addChannels(a.channels)
                dispatch(UiEvent.Note(when {
                    added == null -> t("mainviewmodel.mesh_node_not_linked_2")
                    a.channels.isEmpty() -> t("mainviewmodel.only_the_public_channel")
                    added.isEmpty() -> t("mainviewmodel.channels_already_there_or")
                    else -> t("mainviewmodel.mesh_channel_added") + added.joinToString(", ")
                }, log = added?.isNotEmpty() == true))
            }
            // Asked twice on the camera: pairing changes the server; the result shows on the «Сервер» page.
            is io.github.sirruf.ember.qr.QrAction.Pair -> pair(a.raw)
            is io.github.sirruf.ember.qr.QrAction.Event -> {
                val r = io.github.sirruf.ember.tools.Alarms.add(getApplication(), a.at, a.title.take(60), timer = false, reminder = true)
                val hm = java.time.Instant.ofEpochMilli(r.at).atZone(java.time.ZoneId.systemDefault()).toLocalTime().toString().take(5)
                dispatch(UiEvent.Note(t("qr.event.set", "time" to hm, "what" to a.title.take(40)), log = true))
            }
            else -> Unit
        }
    }

    fun sosStop(note: String = t("sos.stopped")) {
        if (_sos.value == null) return
        sosJob?.cancel(); sosJob = null
        _sos.value = null
        dispatch(UiEvent.Note(note, log = true))
    }

    private fun sfxCue(c: Cue) = io.github.sirruf.ember.audio.Sfx.play(c)

    companion object {
        const val REFINE_TIMEOUT_MS = 4_000L
        const val UPDATE_FIRST_MS = 2 * 60_000L
        const val UPDATE_EVERY_MS = 24 * 60 * 60_000L
    }
}

/** Settings → Data → «Геопозиция ассистенту» (on by default): the assistant may ask the R1 where it is. */
fun geoForAssistant(c: android.content.Context): Boolean =
    c.getSharedPreferences("r1-settings", android.content.Context.MODE_PRIVATE).getBoolean("geo_assistant", true)

fun toggleGeoForAssistant(c: android.content.Context): Boolean = (!geoForAssistant(c)).also {
    c.getSharedPreferences("r1-settings", android.content.Context.MODE_PRIVATE).edit().putBoolean("geo_assistant", it).apply()
}

/** Settings → Voice → «Озвучка ответов» (on by default). */
/** A wheel click sooner than this after the last one is a spin: it does not cross the deck's seam. */
private const val SEAM_PAUSE_MS = 180L

fun speakAnswers(c: android.content.Context): Boolean =
    c.getSharedPreferences("r1-settings", android.content.Context.MODE_PRIVATE).getBoolean("speak_answers", true)

fun toggleSpeakAnswers(c: android.content.Context): Boolean = (!speakAnswers(c)).also {
    c.getSharedPreferences("r1-settings", android.content.Context.MODE_PRIVATE).edit().putBoolean("speak_answers", it).apply()
}