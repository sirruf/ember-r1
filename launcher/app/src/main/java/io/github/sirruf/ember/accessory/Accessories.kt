package io.github.sirruf.ember.accessory

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.sirruf.ember.bluetooth.BluetoothController
import io.github.sirruf.ember.ui.KeyField
import io.github.sirruf.ember.ui.KeySession
import io.github.sirruf.ember.ui.Keys
import io.github.sirruf.ember.ui.t
import io.github.sirruf.ember.mesh.MeshClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** The accessories EMBER knows. Their home rows and functions exist only once one is paired. */
enum class AccKind(private val key: String, val deck: String, val mark: String) {
    Mesh("acc.mesh", "MESH", "◆"),
    Flipper("acc.flipper", "FLIPPER", "⌁");

    val title: String get() = t(key)
}

data class Accessory(val kind: AccKind, val address: String, val name: String)

enum class AccLink { Off, Connecting, On }

data class AccState(
    val supported: Boolean = true,
    val paired: List<Accessory> = emptyList(),
    val link: Map<String, AccLink> = emptyMap(),
    val battery: Map<String, Int> = emptyMap(),
    val scanning: Boolean = false,
    val found: List<Accessory> = emptyList(),
    /** The accessory being paired. */
    val busy: String? = null,
    val message: String? = null,
    /** Paired but switched off in Settings → Devices: no link, no home row, no assistant tools. */
    val off: Set<String> = emptySet(),
) {
    fun of(kind: AccKind): Accessory? = paired.firstOrNull { it.kind == kind }
    fun linkOf(a: Accessory): AccLink = link[a.address] ?: AccLink.Off
    fun enabled(a: Accessory): Boolean = a.address !in off
    /** The kinds in use: paired and switched on. */
    val kinds: Set<AccKind> get() = paired.filter { enabled(it) }.map { it.kind }.toSet()
}

/**
 * Settings → Devices: finds MESH nodes (Meshtastic) and Flipper Zero over BLE, pairs them with the code from their
 * screen (typed on the EMBER keyboard), keeps a GATT link to each paired one and reads its battery.
 * Headphones stay with [BluetoothController]; accessories are hidden from its lists.
 */
@SuppressLint("MissingPermission")
class Accessories(context: Context, private val bt: BluetoothController) {
    private val app = context.applicationContext
    private val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
    private val prefs = app.getSharedPreferences("accessories", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(AccState(supported = adapter != null, paired = load(), off = prefs.getStringSet("off", emptySet())!!.toSet()))
    val state: StateFlow<AccState> = _state.asStateFlow()
    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Flashes for the home screen: «✓ MESH — НА ГЛАВНОМ», «MESH ЗАБЫТ». */
    val notes: SharedFlow<String> = _notes

    private val found = LinkedHashMap<String, Accessory>()
    private val links = HashMap<String, GattLink>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** The MESH node's messages, nodes and channels (kept even while it is away). */
    val mesh = MeshClient(app, scope).apply {
        onBattery = { b -> _state.value.of(AccKind.Mesh)?.let { a -> _state.update { it.copy(battery = it.battery + (a.address to b)) } } }
    }
    /** Flipper Zero RPC: info, the mirrored screen, its buttons. */
    val flipper = FlipperClient(scope)
    private var started = false

    fun start() {
        if (started || adapter == null) return
        started = true
        bt.isAccessory = { a -> a == _state.value.busy || _state.value.paired.any { it.address == a } }
        bt.accessoryRequest = ::onPairingRequest
        app.registerReceiver(bonds, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), Context.RECEIVER_EXPORTED)
        // Bluetooth off and on again (airplane mode, the quick settings): links die with it; open them anew.
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1)) {
                    android.bluetooth.BluetoothAdapter.STATE_ON -> _state.value.paired.forEach { reconnect(it) }
                    android.bluetooth.BluetoothAdapter.STATE_OFF -> _state.value.paired.forEach { drop(it) }
                }
            }
        }, IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED), Context.RECEIVER_EXPORTED)
        _state.value.paired.forEach { connect(it) }
    }

    // ---- Finding ----

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            val a = classify(r) ?: return
            if (_state.value.paired.any { it.address == a.address }) return
            found[a.address] = a
            _state.value = _state.value.copy(found = found.values.toList())
        }
        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "scan failed $errorCode")
            _state.value = _state.value.copy(scanning = false, message = t("accessories.scan_did_not_start", "errorcode" to errorCode))
        }
    }

    fun scan() {
        val sc = adapter?.bluetoothLeScanner ?: return say(t("accessories.turn_bluetooth_on"))
        if (_state.value.scanning) return
        found.clear()
        _state.value = _state.value.copy(scanning = true, found = emptyList(), message = null)
        runCatching { sc.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb) }
            .onFailure { _state.value = _state.value.copy(scanning = false); say(t("accessories.no_bluetooth_access")) }
        main.postDelayed(stopTask, SCAN_MS)
    }

    private val stopTask = Runnable { stopScan() }

    fun stopScan() {
        main.removeCallbacks(stopTask)
        if (!_state.value.scanning) return
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCb) }
        _state.value = _state.value.copy(scanning = false)
    }

    // ---- Pairing ----

    fun pair(a: Accessory) {
        val d = device(a.address) ?: return
        stopScan()
        _state.value = _state.value.copy(busy = a.address, message = t("common.pairing_with", "name" to a.name))
        codeAsked = false
        if (d.bondState == BluetoothDevice.BOND_BONDED) return added(a)
        // Over LE, said explicitly: after Bluetooth restarts the stack forgets the device is LE-only and tries the
        // classic way (name request → «Page Timeout»), which a Flipper or a MESH node never answers.
        val started = runCatching { BluetoothDevice::class.java.getMethod("createBond", Int::class.javaPrimitiveType).invoke(d, BluetoothDevice.TRANSPORT_LE) as Boolean }
            .getOrElse { runCatching { d.createBond() }.getOrDefault(false) }
        if (!started) {
            _state.value = _state.value.copy(busy = null)
            say(t("common.could_not_start_pairing"))
            return
        }
        // Only this attempt's own timeout may speak (an older one firing later would hide the real reason).
        main.removeCallbacks(pairTimeout)
        pairTimeout = Runnable { if (_state.value.busy == a.address) { _state.value = _state.value.copy(busy = null); say(t("accessories.pairing_did_not_finish")) } }
        main.postDelayed(pairTimeout, 90_000)
    }

    /** From [BluetoothController]'s receiver: true — this request is ours and handled (the system dialog is not shown). */
    private fun onPairingRequest(d: BluetoothDevice, variant: Int): Boolean {
        val a = found[d.address]?.takeIf { it.address == _state.value.busy } ?: return false
        Log.i(TAG, "pairing request ${d.address} variant $variant")
        when (variant) {
            BluetoothDevice.PAIRING_VARIANT_PIN, VARIANT_PIN_16 -> askCode(d, a)
            BluetoothDevice.PAIRING_VARIANT_PASSKEY_CONFIRMATION, VARIANT_CONSENT -> runCatching { d.setPairingConfirmation(true) }
                .onFailure { say(t("accessories.could_not_confirm_pairing")) }
            else -> return false
        }
        return true
    }

    /** The accessory shows a code (Meshtastic: on the node's screen, or 123456 without one; Flipper: on its screen). */
    private var pairTimeout = Runnable {}

    /** The device asked for a code in this attempt (no request at all = it refused on its own). */
    @Volatile private var codeAsked = false

    private fun askCode(d: BluetoothDevice, a: Accessory) {
        codeAsked = true
        var sent = false
        val where = if (a.kind == AccKind.Mesh) t("accessories.on_the_nodes_screen") else t("accessories.on_the_flippers_screen")
        Keys.open(KeySession(KeyField.Pin, t("common.code"), "// ${a.kind.deck} · ${a.name}", "000000", t("common.pair"),
            info = t("acc.code", "where" to where).uppercase(), maxLength = 6, minLength = 6,
            onDone = { code ->
                val ok = code.length == 6 && code.all { it.isDigit() } && runCatching { d.setPin(code.toByteArray()) }.getOrDefault(false)
                sent = ok
                ok
            },
            onClose = { if (!sent) runCatching { BluetoothDevice::class.java.getMethod("cancelBondProcess").invoke(d) } }))
    }

    private val bonds = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
            if (d.address != _state.value.busy) return
            val now = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
            val before = i.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR)
            when {
                now == BluetoothDevice.BOND_BONDED -> { main.removeCallbacks(pairTimeout); found[d.address]?.let { added(it) } }
                now == BluetoothDevice.BOND_NONE && before == BluetoothDevice.BOND_BONDING -> {
                    main.removeCallbacks(pairTimeout)
                    Keys.session.value?.takeIf { it.kind == KeyField.Pin }?.let { Keys.close() }
                    _state.value = _state.value.copy(busy = null)
                    val kind = found[d.address]?.kind
                    say(failText(kind, i.getIntExtra("android.bluetooth.device.extra.REASON", -1), codeAsked))
                }
            }
        }
    }

    /** Why pairing failed, in words that say what to do (the system's hidden UNBOND_REASON_* codes). */
    private fun failText(kind: AccKind?, reason: Int, asked: Boolean): String = when {
        reason == 6 || (asked && reason == 3) -> t("accessories.the_code_was_not")
        kind == AccKind.Flipper && !asked -> t("accessories.the_flipper_refused_on")
        kind == AccKind.Flipper -> t("accessories.did_not_pair_the")
        else -> t("accessories.did_not_pair_wrong")
    }

    private fun added(a: Accessory) {
        val list = _state.value.paired.filter { it.kind != a.kind } + a // one of each kind
        _state.value.paired.filter { it.kind == a.kind && it.address != a.address }.forEach { drop(it) }
        found.remove(a.address)
        save(list)
        _state.value = _state.value.copy(paired = list, busy = null, found = found.values.toList(), message = null)
        _notes.tryEmit(t("accessories.on_home", "deck" to a.kind.deck))
        connect(a)
    }

    fun forget(a: Accessory) {
        drop(a)
        runCatching { BluetoothDevice::class.java.getMethod("removeBond").invoke(device(a.address)) }
        val list = _state.value.paired.filter { it.address != a.address }
        save(list)
        val off = _state.value.off - a.address
        prefs.edit().putStringSet("off", off).apply()
        _state.value = _state.value.copy(paired = list, link = _state.value.link - a.address, battery = _state.value.battery - a.address, off = off)
        if (a.kind == AccKind.Mesh) mesh.clear()
        _notes.tryEmit(t("accessories.forgotten_off_home", "deck" to a.kind.deck))
    }

    // ---- Link ----

    fun reconnect(a: Accessory) { drop(a); connect(a) }

    /** Settings → Devices → «Подключение»: off drops the link and keeps it dropped (the pairing stays). */
    fun setEnabled(a: Accessory, on: Boolean) {
        val off = if (on) _state.value.off - a.address else _state.value.off + a.address
        prefs.edit().putStringSet("off", off).apply()
        _state.update { it.copy(off = off) }
        if (on) connect(a) else { drop(a); if (a.kind == AccKind.Mesh) mesh.detach() else flipper.detach() }
    }

    private fun connect(a: Accessory) {
        if (a.address in _state.value.off) return
        val d = device(a.address) ?: return
        if (links.containsKey(a.address)) return
        val link = GattLink(app, d, scope,
            onLink = { l -> setLink(a.address, l); if (l != AccLink.On) { if (a.kind == AccKind.Mesh) mesh.detach() else flipper.detach() } },
            onNotify = { uuid, v ->
                if (a.kind == AccKind.Mesh) mesh.onNotify(uuid, v)
                else if (uuid == GattLink.BATTERY_LEVEL) battery(a.address, v) else flipper.onNotify(uuid, v)
            },
        ) {
            if (a.kind == AccKind.Mesh) mesh.session(this)
            else {
                read(GattLink.BATTERY_SERVICE, GattLink.BATTERY_LEVEL)?.let { battery(a.address, it) }
                notify(GattLink.BATTERY_SERVICE, GattLink.BATTERY_LEVEL)
                flipper.session(this)
            }
        }
        links[a.address] = link
        link.open()
    }

    private fun drop(a: Accessory) {
        links.remove(a.address)?.close()
        setLink(a.address, AccLink.Off)
    }

    private fun battery(addr: String, v: ByteArray) {
        val pct = v.firstOrNull()?.toInt()?.and(0xFF) ?: return
        if (pct in 0..100) _state.update { it.copy(battery = it.battery + (addr to pct)) }
    }

    private fun setLink(addr: String, l: AccLink) = _state.update { it.copy(link = it.link + (addr to l)) }

    // ---- Helpers ----

    fun clearMessage() { _state.value = _state.value.copy(message = null) }
    private fun say(m: String) { _state.value = _state.value.copy(message = m) }
    private fun device(addr: String): BluetoothDevice? = runCatching { adapter?.getRemoteDevice(addr) }.getOrNull()

    private fun load(): List<Accessory> = runCatching {
        val a = JSONArray(prefs.getString("list", "[]"))
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            runCatching { Accessory(AccKind.valueOf(o.getString("kind")), o.getString("address"), o.getString("name")) }.getOrNull()
        }
    }.getOrDefault(emptyList())

    private fun save(list: List<Accessory>) {
        prefs.edit().putString("list", JSONArray(list.map { JSONObject().put("kind", it.kind.name).put("address", it.address).put("name", it.name) }).toString()).apply()
    }

    companion object {
        private const val TAG = "EmberAcc"
        private const val SCAN_MS = 15_000L
        private const val VARIANT_PIN_16 = 7 // hidden: PAIRING_VARIANT_PIN_16_DIGITS
        private const val VARIANT_CONSENT = 3 // hidden: PAIRING_VARIANT_CONSENT
        val MESH_SERVICE: UUID = UUID.fromString("6ba1b218-15a8-461f-9fa8-5dcae273eafd")
        /** Flipper Zero advertises 0x3080 + its body colour (0x3081 black, 0x3082 white, 0x3083 transparent). */
        private val FLIPPER_SERVICES = (0x3080..0x3083).map { UUID.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(it)) }.toSet()

        /** What a scan result is, by its advertised service or name. */
        internal fun kindOf(services: List<UUID>, name: String?): AccKind? = when {
            MESH_SERVICE in services || name?.startsWith("Meshtastic") == true -> AccKind.Mesh
            services.any { it in FLIPPER_SERVICES } || name?.startsWith("Flipper ") == true -> AccKind.Flipper
            else -> null
        }

        private fun classify(r: ScanResult): Accessory? {
            val name = r.scanRecord?.deviceName ?: runCatching { r.device.name }.getOrNull()
            val kind = kindOf(r.scanRecord?.serviceUuids.orEmpty().map { it.uuid }, name) ?: return null
            return Accessory(kind, r.device.address, name?.takeIf { it.isNotBlank() } ?: r.device.address)
        }
    }
}
