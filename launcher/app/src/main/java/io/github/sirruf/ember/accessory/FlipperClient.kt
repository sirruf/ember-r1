package io.github.sirruf.ember.accessory

import android.util.Log
import io.github.sirruf.ember.accessory.FlipperCodec.Key
import io.github.sirruf.ember.accessory.FlipperCodec.Press
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

data class FlipperState(
    /** The RPC answers on this link. */
    val ready: Boolean = false,
    val info: Map<String, String> = emptyMap(),
    val power: Map<String, String> = emptyMap(),
    val sdTotal: Long = 0,
    val sdFree: Long = 0,
    /** The last screen frame (1024 bytes, 128×64), while the screen stream runs. */
    val frame: ByteArray? = null,
    val streaming: Boolean = false,
    val error: String? = null,
) {
    val firmware: String get() = listOf(info["firmware_version"], info["firmware_branch"]).firstOrNull { !it.isNullOrBlank() } ?: "—"
    val name: String get() = info["hardware_name"] ?: ""
}

/**
 * Flipper Zero over its BLE serial service: RPC requests out, answers and screen frames in. The Flipper keeps a
 * small receive buffer and tells how much is free (the overflow characteristic); writes wait for room.
 */
class FlipperClient(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(FlipperState())
    val state: StateFlow<FlipperState> = _state.asStateFlow()
    private var link: GattLink? = null
    private val framer = FlipperCodec.Framer()
    private var nextId = 1
    private val waiters = HashMap<Int, Channel<FlipperCodec.Msg>>()
    private val sending = Mutex()
    @Volatile private var free = 0L
    private var chunk = 20
    /** The person looks at the mirrored screen: keep the stream going (also after a reconnection). */
    @Volatile private var wantScreen = false

    suspend fun session(l: GattLink) {
        link = l
        framer.reset()
        Log.i(TAG, "serial chars " + l.props(SERVICE).map { (k, v) -> "${k.toString().take(8)}=$v" })
        chunk = ((l.mtu(512) ?: 23) - 3).coerceIn(20, 509)
        if (!l.notify(SERVICE, RX)) { _state.update { it.copy(error = "rx") }; return }
        val ov = l.notify(SERVICE, OVERFLOW)
        free = l.read(SERVICE, OVERFLOW)?.let { be(it) } ?: 1024
        Log.i(TAG, "mtu chunk $chunk, overflow notify $ov, free $free")
        l.read(GattLink.BATTERY_SERVICE, GattLink.BATTERY_LEVEL)
        // A screen stream from a session before this one (the launcher restarted while it ran) may still pour in, and
        // we joined it mid-frame: stop it, let the tail go by, start reading clean.
        call(FlipperCodec.SCREEN_STOP_REQ, listOf(ByteArray(0)), 1_500)
        delay(400)
        framer.reset()
        val ping = request(FlipperCodec.PING_REQ, FlipperCodec.W().bytes(1, byteArrayOf(1, 2, 3)).done())
        _state.update { it.copy(ready = ping.isNotEmpty(), error = if (ping.isEmpty()) "no answer" else null) }
        if (ping.isEmpty()) return
        refresh()
        if (wantScreen) screen(true)
    }

    fun detach() { appGone(); link = null; waiters.values.forEach { it.close() }; waiters.clear(); _state.update { it.copy(ready = false, streaming = false, frame = null) } }

    /** Device info, power and the SD card. */
    suspend fun refresh() {
        val info = request(FlipperCodec.DEVICE_INFO_REQ).associate { FlipperCodec.str(it.body, 1) to FlipperCodec.str(it.body, 2) }
        val power = request(FlipperCodec.POWER_INFO_REQ).associate { FlipperCodec.str(it.body, 1) to FlipperCodec.str(it.body, 2) }
        val sd = request(FlipperCodec.STORAGE_INFO_REQ, FlipperCodec.path("/ext")).firstOrNull()
        _state.update { it.copy(info = info.ifEmpty { it.info }, power = power.ifEmpty { it.power },
            sdTotal = sd?.let { m -> FlipperCodec.num(m.body, 1) } ?: it.sdTotal, sdFree = sd?.let { m -> FlipperCodec.num(m.body, 2) } ?: it.sdFree) }
    }

    fun onNotify(uuid: UUID, v: ByteArray) {
        when (uuid) {
            OVERFLOW -> free = be(v)
            RX -> framer.feed(v).forEach { b ->
                val m = runCatching { FlipperCodec.parse(b) }.getOrNull() ?: return@forEach
                if (m.field == FlipperCodec.APP_DATA) { (FlipperCodec.fields(m.body)[1]?.firstOrNull() as? ByteArray)?.let { appLine(it) }; return@forEach }
                if (m.field == FlipperCodec.APP_STATE && FlipperCodec.num(m.body, 1) == 0L) { appGone(); return@forEach }
                if (m.field == FlipperCodec.SCREEN_FRAME) {
                    (FlipperCodec.fields(m.body)[1]?.firstOrNull() as? ByteArray)?.let { f -> _state.update { it.copy(frame = f, streaming = true) } }
                } else synchronized(waiters) { waiters[m.id] }?.trySend(m)
            }
        }
    }

    /** The mirrored screen on or off. */
    fun screenWanted(on: Boolean) {
        wantScreen = on
        scope.launch { screen(on) }
    }

    private suspend fun screen(on: Boolean) {
        if (!_state.value.ready) return
        request(if (on) FlipperCodec.SCREEN_START_REQ else FlipperCodec.SCREEN_STOP_REQ)
        if (!on) _state.update { it.copy(streaming = false) }
    }

    /** A button on the Flipper: short (press, short, release) or long. */
    fun key(k: Key, long: Boolean = false) = scope.launch {
        if (!_state.value.ready) return@launch
        listOf(Press.PRESS, if (long) Press.LONG else Press.SHORT, Press.RELEASE).forEach { t ->
            send(FlipperCodec.request(next(), FlipperCodec.INPUT_REQ, FlipperCodec.input(k, t)))
        }
    }

    private fun next(): Int = synchronized(waiters) { nextId = if (nextId >= 0x7FFFFFF0) 1 else nextId + 1; nextId }

    /** One request; the answers until has_next ends (several for device info). Empty — no answer in time. */
    private suspend fun request(field: Int, body: ByteArray = ByteArray(0)): List<FlipperCodec.Msg> =
        call(field, listOf(body)).second.filter { it.status == 0 && it.field != FlipperCodec.EMPTY }

    /**
     * A request in one or more parts (a file write goes as several, has_next on all but the last) → the status of
     * the last answer (−1: none in time) and every answer.
     */
    private suspend fun call(field: Int, bodies: List<ByteArray>, timeoutMs: Long = 6_000): Pair<Int, List<FlipperCodec.Msg>> {
        val id = next()
        val ch = Channel<FlipperCodec.Msg>(Channel.UNLIMITED)
        synchronized(waiters) { waiters[id] = ch }
        try {
            bodies.forEachIndexed { i, b -> if (!send(FlipperCodec.request(id, field, b, hasNext = i < bodies.size - 1))) return -1 to emptyList() }
            val out = mutableListOf<FlipperCodec.Msg>()
            var status = -1
            withTimeoutOrNull(timeoutMs) {
                for (m in ch) { out += m; status = m.status; if (!m.hasNext) break }
            }
            return status to out
        } finally { synchronized(waiters) { waiters.remove(id) } }
    }

    // ---- Our apps on the Flipper (flipper/ember_*): one runs at a time ----

    /** Which of our apps runs on the Flipper now (its path), null — none. Its data lines go to it. */
    @Volatile private var running: String? = null
    private var appJob: kotlinx.coroutines.Job? = null
    /** Start and stop one after another: the Flipper must not get a start while the last run is still closing. */
    private val appLock = Mutex()
    private var appClosed: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /**
     * Puts [fap] at [path] when missing or changed, closes the other app of ours if one runs, starts this one, then
     * [then]. [phase] reports the steps; the result is null or what went wrong.
     */
    private fun runApp(fap: ByteArray, path: String, phase: (AirPhase, AirError?) -> Unit, then: suspend () -> Unit) {
        val before = appJob
        appJob = scope.launch {
            before?.join() // a stop still running finishes first
            appLock.withLock {
                if (running == path) return@withLock
                if (!_state.value.ready) { phase(AirPhase.Off, AirError.NoLink); return@withLock }
                if (running != null) closeApp()
                phase(AirPhase.Installing, null)
                val md5 = java.security.MessageDigest.getInstance("MD5").digest(fap).joinToString("") { "%02x".format(it) }
                val there = request(FlipperCodec.STORAGE_MD5_REQ, FlipperCodec.path(path)).firstOrNull()?.let { FlipperCodec.str(it.body, 1) }
                if (there != md5) {
                    call(FlipperCodec.STORAGE_MKDIR_REQ, listOf(FlipperCodec.path(path.substringBeforeLast('/'))))
                    val parts = fap.toList().chunked(512).map { FlipperCodec.writePart(path, it.toByteArray()) }
                    Log.i(TAG, "app: writing $path, ${fap.size} bytes")
                    val (st, _) = call(FlipperCodec.STORAGE_WRITE_REQ, parts, 30_000)
                    if (st != 0) { Log.w(TAG, "app: write status $st"); phase(AirPhase.Off, AirError.Install); return@withLock }
                }
                phase(AirPhase.Starting, null)
                var (st, _) = call(FlipperCodec.APP_START_REQ, listOf(FlipperCodec.appStart(path, "RPC")), 10_000)
                if (st == FlipperCodec.ERROR_APP_LOCKED) {
                    // One of ours from before (the link came back, or the launcher restarted) still runs: close it, once.
                    closeApp()
                    st = call(FlipperCodec.APP_START_REQ, listOf(FlipperCodec.appStart(path, "RPC")), 10_000).first
                }
                if (st != 0) { Log.w(TAG, "app: start status $st"); phase(AirPhase.Off, if (st == FlipperCodec.ERROR_APP_LOCKED) AirError.Busy else AirError.Start); return@withLock }
                running = path
                then()
            }
        }
    }

    private fun stopApp(path: String, done: () -> Unit) {
        appJob?.let { if (running != path) it.cancel() }
        val before = appJob
        appJob = scope.launch {
            before?.join()
            appLock.withLock { if (running == path) closeApp(); done() }
        }
    }

    /** Under [appLock]: asks the running app to close and waits until the Flipper says it has. */
    private suspend fun closeApp() {
        if (_state.value.ready) {
            val closed = kotlinx.coroutines.CompletableDeferred<Unit>().also { appClosed = it }
            call(FlipperCodec.APP_EXIT_REQ, listOf(ByteArray(0)))
            withTimeoutOrNull(3_000) { closed.await() }
            delay(300)
        }
        running = null
    }

    private suspend fun appSend(line: String) { if (running != null) call(FlipperCodec.APP_DATA, listOf(FlipperCodec.data(line.toByteArray()))) }

    private fun appLine(b: ByteArray) = when (running) {
        AIR_PATH -> airLine(b)
        CARD_PATH -> cardLine(b)
        else -> Unit
    }

    private fun appGone() {
        running = null
        appClosed?.complete(Unit)
        _air.update { it.copy(phase = AirPhase.Off, rssi = null) }
        _card.update { it.copy(phase = AirPhase.Off) }
    }

    // ---- EMBER Air: Sub-GHz, receive only ----

    private val _air = MutableStateFlow(AirState())
    val air: StateFlow<AirState> = _air.asStateFlow()

    fun airStart(fap: ByteArray, freq: Long, am: Boolean) {
        _air.update { it.copy(freq = freq, am = am) }
        runApp(fap, AIR_PATH, { ph, err -> _air.update { it.copy(phase = ph, error = err) } }) {
            appSend("p\t" + (if (am) 0 else 1)); appSend("f\t$freq")
        }
    }

    fun airStop() = stopApp(AIR_PATH) { _air.update { it.copy(phase = AirPhase.Off, rssi = null) } }

    fun airTune(freq: Long, am: Boolean) {
        _air.update { it.copy(freq = freq, am = am) }
        scope.launch { if (running == AIR_PATH) { appSend("p\t" + (if (am) 0 else 1)); appSend("f\t$freq") } }
    }

    fun airClear() = _air.update { it.copy(signals = emptyList()) }

    private fun airLine(b: ByteArray) {
        val p = b.toString(Charsets.UTF_8).split('\t')
        when (p.firstOrNull()) {
            "hello" -> _air.update { it.copy(phase = AirPhase.On, freq = p.getOrNull(1)?.toLongOrNull() ?: it.freq, am = p.getOrNull(2) != "1", error = null) }
            "r" -> _air.update { it.copy(rssi = (p.getOrNull(1)?.toIntOrNull() ?: return@update it) / 10f, phase = AirPhase.On) }
            "s" -> {
                val text = p.drop(3).joinToString(" ").trim()
                val sig = Air.signal(text, p.getOrNull(1)?.toLongOrNull() ?: 0, (p.getOrNull(2)?.toIntOrNull() ?: -1000) / 10, System.currentTimeMillis())
                _air.update { it.copy(signals = Air.add(it.signals, sig)) }
            }
            "error" -> _air.update { it.copy(error = AirError.Frequency) }
        }
    }

    // ---- EMBER Card: the type and number of a card, read only ----

    private val _card = MutableStateFlow(CardState())
    val card: StateFlow<CardState> = _card.asStateFlow()

    fun cardStart(fap: ByteArray, rfid: Boolean) {
        _card.update { it.copy(rfid = rfid) }
        runApp(fap, CARD_PATH, { ph, err -> _card.update { it.copy(phase = ph, error = err) } }) {
            appSend("m\t" + if (rfid) "rfid" else "nfc")
            _card.update { it.copy(flipper = savedOnFlipper()) }
        }
    }

    fun cardStop() = stopApp(CARD_PATH) { _card.update { it.copy(phase = AirPhase.Off) } }

    fun cardMode(rfid: Boolean) {
        _card.update { it.copy(rfid = rfid) }
        scope.launch { if (running == CARD_PATH) appSend("m\t" + if (rfid) "rfid" else "nfc") }
    }

    /** The cards saved on the Flipper: their files, read for the kind and number. */
    private suspend fun savedOnFlipper(): List<CardRead> = listOf("/ext/nfc" to ".nfc", "/ext/lfrfid" to ".rfid").flatMap { (dir, ext) ->
        val files = call(FlipperCodec.STORAGE_LIST_REQ, listOf(FlipperCodec.path(dir))).second.filter { it.status == 0 }
            .flatMap { m -> FlipperCodec.fields(m.body)[1].orEmpty().mapNotNull { it as? ByteArray } }
            .map { f -> FlipperCodec.str(f, 2) to FlipperCodec.num(f, 3) }
            .filter { (n, size) -> n.endsWith(ext) && size in 1..65_536 }
            .take(40)
        Log.i(TAG, "cards: $dir has ${files.size} $ext files")
        files.mapNotNull { (n, _) ->
            val text = call(FlipperCodec.STORAGE_READ_REQ, listOf(FlipperCodec.path("$dir/$n")), 10_000).second.filter { it.status == 0 }
                .flatMap { m -> FlipperCodec.fields(m.body)[1].orEmpty().mapNotNull { (it as? ByteArray)?.let { f -> FlipperCodec.fields(f)[4]?.firstOrNull() as? ByteArray } } }
                .fold(ByteArray(0)) { a, b -> a + b }.toString(Charsets.UTF_8)
            Cards.fromFile("$dir/$n", text)
        }
    }.also { Log.i(TAG, "cards saved on the Flipper: ${it.size}") }

    private fun cardLine(b: ByteArray) {
        val p = b.toString(Charsets.UTF_8).split('\t')
        if (io.github.sirruf.ember.BuildConfig.DEBUG) Log.i(TAG, "card: ${p.take(3).joinToString(" ")}") // card data stays out of release logs
        when (p.firstOrNull()) {
            "hello" -> _card.update { it.copy(phase = AirPhase.On, error = null) }
            "c" -> Cards.read(p, System.currentTimeMillis())?.let { r -> _card.update { it.copy(phase = AirPhase.On, reads = Cards.add(it.reads, r)) } }
        }
    }

    private suspend fun send(frame: ByteArray): Boolean = sending.withLock {
        val l = link ?: return false
        var i = 0
        while (i < frame.size) {
            val n = minOf(chunk, frame.size - i)
            // The Flipper's buffer is full: ask how much room there is now (it does not always notify).
            var waited = 0
            while (free in 0 until n && waited < 3000) {
                l.read(SERVICE, OVERFLOW)?.let { free = be(it) }
                if (free < n) { delay(30); waited += 30 }
            }
            if (waited >= 3000) Log.w(TAG, "no room reported, sending anyway (free $free)")
            if (!l.write(SERVICE, TX, frame.copyOfRange(i, i + n))) return false
            free -= n; i += n
        }
        true
    }

    private fun be(v: ByteArray): Long = v.take(4).fold(0L) { a, b -> (a shl 8) or (b.toLong() and 0xFF) }

    companion object {
        private const val TAG = "EmberFlipper"
        val SERVICE: UUID = UUID.fromString("8fe5b3d5-2e7f-4a98-2a48-7acc60fe0000")
        /** We write here. */
        val TX: UUID = UUID.fromString("19ed82ae-ed21-4c9d-4145-228e62fe0000")
        /** The Flipper answers here (indications). */
        val RX: UUID = UUID.fromString("19ed82ae-ed21-4c9d-4145-228e61fe0000")
        /** Free room in the Flipper's receive buffer, 4 bytes big-endian. */
        const val AIR_PATH = "/ext/apps/Sub-GHz/ember_air.fap"
        const val CARD_PATH = "/ext/apps/NFC/ember_card.fap"
        val OVERFLOW: UUID = UUID.fromString("19ed82ae-ed21-4c9d-4145-228e63fe0000")
    }
}
