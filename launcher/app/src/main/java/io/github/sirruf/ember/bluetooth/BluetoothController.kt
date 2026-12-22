package io.github.sirruf.ember.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.sirruf.ember.ui.t
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BtDevice(
    val address: String,
    val name: String,
    val bonded: Boolean,
    val connected: Boolean = false,
    /** Headphones or a speaker (audio class or the A2DP/headset profile). */
    val audio: Boolean = false,
    val battery: Int? = null,
)

/** Someone found the R1 while it was visible and asks to pair: [code] is the number both show (null — there is none). */
data class BtRequest(val address: String, val name: String, val code: String?)

enum class PairAnswer { Confirm, Ask, Refuse }

/**
 * What to do with a pairing request: one the person started here is confirmed on its own; a stranger's is asked about,
 * and only while the R1 is visible ([BluetoothController.find]); a code to type in cannot be answered from here.
 */
internal fun pairAnswer(ours: Boolean, visible: Boolean, variant: Int): PairAnswer = when {
    ours -> PairAnswer.Confirm
    visible && (variant == BluetoothDevice.PAIRING_VARIANT_PASSKEY_CONFIRMATION || variant == PAIRING_VARIANT_CONSENT) -> PairAnswer.Ask
    else -> PairAnswer.Refuse
}

/** BluetoothDevice.PAIRING_VARIANT_CONSENT (hidden): «pair?» with no code — AirPods and most headphones. */
internal const val PAIRING_VARIANT_CONSENT = 3

data class BtState(
    val supported: Boolean = true,
    /** BLUETOOTH_CONNECT and BLUETOOTH_SCAN are granted (the page asks for them). */
    val permitted: Boolean = false,
    /** BLUETOOTH_PRIVILEGED: EMBER 0.1.7+ allowlists it; without it pairing cannot be confirmed (no Settings app). */
    val privileged: Boolean = false,
    val enabled: Boolean = false,
    val paired: List<BtDevice> = emptyList(),
    val found: List<BtDevice> = emptyList(),
    val scanning: Boolean = false,
    /** Address being paired or connected right now. */
    val busy: String? = null,
    val message: String? = null,
    /** Others can find the R1 (while «Найти устройства» works). */
    val visible: Boolean = false,
    /** The name they see. */
    val myName: String = "",
    val request: BtRequest? = null,
)

/**
 * Bluetooth for headphones (AirPods and the like): on/off, find, pair, connect, disconnect, forget.
 * EMBER has no Settings app, so the pairing request it would show comes here: a pairing the person started on the
 * R1 is confirmed on its own (setPairingConfirmation needs BLUETOOTH_PRIVILEGED). A car looks for the phone itself:
 * [find] makes the R1 visible for a while, and its request waits for the person's press. Nobody else's is accepted.
 */
@SuppressLint("MissingPermission")
class BluetoothController(private val context: Context) {
    private val app = context.applicationContext
    private val adapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(BtState(supported = adapter != null))
    val state: StateFlow<BtState> = _state.asStateFlow()

    private var a2dp: BluetoothA2dp? = null
    private var headset: BluetoothHeadset? = null
    private val found = LinkedHashMap<String, BtDevice>()
    private val batteries = HashMap<String, Int>()
    /** The device the person asked to pair, and when: only its pairing request is confirmed. */
    private var pairing: Pair<String, Long>? = null
    private var started = 0
    /** Accessories (Settings → Devices) pair themselves: their requests go there and they stay out of these lists. */
    var accessoryRequest: ((BluetoothDevice, Int) -> Boolean)? = null
    var isAccessory: (String) -> Boolean = { false }

    fun permitted(): Boolean = listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        .all { app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun privileged(): Boolean = app.checkSelfPermission(Manifest.permission.BLUETOOTH_PRIVILEGED) == PackageManager.PERMISSION_GRANTED

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d = deviceOf(i)
            when (i.action) {
                BluetoothDevice.ACTION_FOUND -> if (d != null && d.bondState != BluetoothDevice.BOND_BONDED) {
                    val name = runCatching { d.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
                    found[d.address] = BtDevice(d.address, name, bonded = false, audio = isAudio(d))
                }
                BluetoothAdapter.ACTION_DISCOVERY_STARTED -> _state.value = _state.value.copy(scanning = true)
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> _state.value = _state.value.copy(scanning = false)
                BluetoothDevice.ACTION_PAIRING_REQUEST -> if (d != null) onPairingRequest(d, i)
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> if (d != null) onBond(d, i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR),
                    i.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR))
                ACTION_BATTERY -> if (d != null) i.getIntExtra(EXTRA_BATTERY, -1).let { if (it in 0..100) batteries[d.address] = it else batteries.remove(d.address) }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED, BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED ->
                    if (d != null && i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_CONNECTED && _state.value.busy == d.address)
                        _state.value = _state.value.copy(busy = null, message = t("bluetooth.connected_2", "d" to nameOf(d)))
            }
            refresh()
        }
    }

    private val profiles = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            when (profile) { BluetoothProfile.A2DP -> a2dp = proxy as BluetoothA2dp; BluetoothProfile.HEADSET -> headset = proxy as BluetoothHeadset }
            refresh()
        }
        override fun onServiceDisconnected(profile: Int) {
            when (profile) { BluetoothProfile.A2DP -> a2dp = null; BluetoothProfile.HEADSET -> headset = null }
        }
    }

    /** Lives as long as the app: the pairing request must be answered even when the page is closed. */
    fun start() {
        if (started++ > 0 || adapter == null) return
        app.registerReceiver(receiver, IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(ACTION_BATTERY)
            priority = IntentFilter.SYSTEM_HIGH_PRIORITY - 1
        }, Context.RECEIVER_EXPORTED)
        attachProfiles()
        refresh()
    }

    private fun attachProfiles() {
        val ad = adapter ?: return
        if (!permitted()) return
        if (a2dp == null) runCatching { ad.getProfileProxy(app, profiles, BluetoothProfile.A2DP) }
        if (headset == null) runCatching { ad.getProfileProxy(app, profiles, BluetoothProfile.HEADSET) }
    }

    /** After the permission dialog. */
    fun permissionsChanged() { attachProfiles(); refresh() }

    fun refresh() {
        val ad = adapter ?: return
        val ok = permitted()
        val paired = if (ok) runCatching { ad.bondedDevices.orEmpty() }.getOrDefault(emptySet()).filter { !isAccessory(it.address) }.map { d ->
            val connected = isConnected(d)
            BtDevice(d.address, nameOf(d), bonded = true, connected = connected, audio = isAudio(d),
                battery = if (connected) batteries[d.address] ?: batteryOf(d) else null)
        }.sortedWith(compareByDescending<BtDevice> { it.connected }.thenBy { it.name.lowercase() }) else emptyList()
        val bondedAddrs = paired.map { it.address }.toSet()
        _state.value = _state.value.copy(
            permitted = ok,
            privileged = privileged(),
            enabled = runCatching { ad.isEnabled }.getOrDefault(false),
            myName = if (ok) runCatching { ad.name }.getOrNull().orEmpty() else "",
            paired = paired,
            found = found.values.filter { it.address !in bondedAddrs && !isAccessory(it.address) }.sortedWith(compareByDescending<BtDevice> { it.audio }.thenBy { it.name.lowercase() }),
        )
    }

    fun clearMessage() { _state.value = _state.value.copy(message = null) }

    /** Turning Bluetooth on or off needs BLUETOOTH_PRIVILEGED for an app built for Android 13. */
    @Suppress("DEPRECATION")
    fun setEnabled(on: Boolean) {
        val ad = adapter ?: return
        val ok = runCatching { if (on) ad.enable() else ad.disable() }.getOrDefault(false)
        if (!ok) say(t(if (on) "bt.fail.on" else "bt.fail.off"))
    }

    fun scan() {
        val ad = adapter ?: return
        if (!permitted()) return
        found.clear()
        runCatching { if (ad.isDiscovering) ad.cancelDiscovery(); ad.startDiscovery() }
            .onFailure { say(t("bluetooth.search_did_not_start")) }
        refresh()
        // Discovery runs ~12 s on its own; a second pass catches headphones that came into pairing mode late.
        main.removeCallbacks(rescan)
        main.postDelayed(rescan, 13_000)
    }

    private val rescan = Runnable { if (_state.value.found.isEmpty() && _state.value.enabled) runCatching { adapter?.startDiscovery() } }

    fun stopScan() {
        main.removeCallbacks(rescan)
        runCatching { adapter?.cancelDiscovery() }
    }

    private val unshow = Runnable { hide() }
    private var requestAt = 0L

    /**
     * «Найти устройства», both ways at once, as phones do: the R1 looks for headphones and speakers, and is visible for
     * [VISIBLE_MS] to what looks for a phone itself — a car, a computer; those ask to pair ([answer]).
     */
    fun find() {
        if (!permitted() || _state.value.request != null) return
        clearMessage()
        if (privileged() && scanMode(BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE)) {
            _state.value = _state.value.copy(visible = true)
            main.removeCallbacks(unshow)
            main.postDelayed(unshow, VISIBLE_MS)
        }
        scan()
    }

    /** Hidden again; a request nobody answered is refused. */
    fun hide() {
        main.removeCallbacks(unshow)
        if (!_state.value.visible && _state.value.request == null) return
        _state.value.request?.let { r -> device(r.address)?.let { d -> runCatching { d.setPairingConfirmation(false) } } }
        scanMode(BluetoothAdapter.SCAN_MODE_CONNECTABLE)
        _state.value = _state.value.copy(visible = false, request = null)
    }

    /** The person's answer to [BtState.request]. A press in its first moment was meant for the row before it. */
    fun answer(yes: Boolean) {
        val r = _state.value.request ?: return
        if (yes && android.os.SystemClock.elapsedRealtime() - requestAt < 700) return
        val d = device(r.address)
        val ok = d != null && runCatching { d.setPairingConfirmation(yes) }.onFailure { Log.w(TAG, "pairing answer failed", it) }.getOrDefault(false)
        _state.value = _state.value.copy(request = null, busy = if (yes && ok) r.address else null,
            message = if (!yes) null else if (ok) t("common.pairing_with", "name" to r.name) else t("bt.answer.fail"))
        hide()
    }

    /** @SystemApi setScanMode (BLUETOOTH_SCAN + BLUETOOTH_PRIVILEGED): a status code on Android 13, a boolean before. */
    private fun scanMode(mode: Int): Boolean = runCatching {
        BluetoothAdapter::class.java.getMethod("setScanMode", Int::class.javaPrimitiveType).invoke(adapter, mode).let { it == true || it == 0 }
    }.onFailure { Log.w(TAG, "setScanMode failed", it) }.getOrDefault(false)

    fun pair(address: String) {
        val d = device(address) ?: return
        stopScan(); hide()
        pairing = address to System.currentTimeMillis()
        _state.value = _state.value.copy(busy = address, message = t("bluetooth.pairing_with", "d" to nameOf(d)))
        if (!runCatching { d.createBond() }.getOrDefault(false)) {
            pairing = null
            _state.value = _state.value.copy(busy = null)
            say(t("common.could_not_start_pairing"))
        }
    }

    fun connect(address: String) {
        val d = device(address) ?: return
        stopScan()
        _state.value = _state.value.copy(busy = address, message = t("bluetooth.connecting_2", "d" to nameOf(d)))
        val code = call(d, "connect")
        if (code != null && code != 0) { _state.value = _state.value.copy(busy = null); say(t("bluetooth.did_not_connect_code", "code" to code)) }
        main.postDelayed({ if (_state.value.busy == address) { _state.value = _state.value.copy(busy = null); refresh() } }, 15_000)
    }

    fun disconnect(address: String) {
        val d = device(address) ?: return
        call(d, "disconnect")
        say(t("bluetooth.disconnected", "d" to nameOf(d)))
    }

    fun forget(address: String) {
        val d = device(address) ?: return
        val ok = runCatching { BluetoothDevice::class.java.getMethod("removeBond").invoke(d) as Boolean }.getOrDefault(false)
        say(if (ok) t("bluetooth.forgotten", "d" to nameOf(d)) else t("bluetooth.could_not_forget", "d" to nameOf(d)))
    }

    private fun onPairingRequest(d: BluetoothDevice, i: Intent) {
        if (accessoryRequest?.invoke(d, i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR)) == true) { abortBroadcast(i); return }
        val ours = pairing?.let { (addr, at) -> addr == d.address && System.currentTimeMillis() - at < 60_000 } == true
        val variant = i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR)
        Log.i(TAG, "pairing request ${d.address} variant $variant ours=$ours")
        when (pairAnswer(ours, _state.value.visible, variant)) {
            PairAnswer.Confirm -> {}
            PairAnswer.Ask -> {
                if (_state.value.request != null) return // one question at a time
                stopScan()
                val code = if (variant == BluetoothDevice.PAIRING_VARIANT_PASSKEY_CONFIRMATION)
                    i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_KEY, -1).takeIf { it >= 0 }?.let { "%06d".format(java.util.Locale.ROOT, it) } else null
                requestAt = android.os.SystemClock.elapsedRealtime()
                _state.value = _state.value.copy(request = BtRequest(d.address, nameOf(d), code))
                abortBroadcast(i)
                return
            }
            PairAnswer.Refuse -> { say(t("bt.asks", "name" to nameOf(d))); return }
        }
        val done = runCatching {
            when (variant) {
                BluetoothDevice.PAIRING_VARIANT_PIN -> d.setPin("0000".toByteArray()) // old headsets: the usual PIN
                BluetoothDevice.PAIRING_VARIANT_PASSKEY_CONFIRMATION, PAIRING_VARIANT_CONSENT -> d.setPairingConfirmation(true)
                else -> false
            }
        }.onFailure { Log.w(TAG, "pairing confirm failed", it) }.getOrDefault(false)
        if (done) abortBroadcast(i) else say(t("bluetooth.this_device_wants_a"))
    }

    private fun abortBroadcast(@Suppress("UNUSED_PARAMETER") i: Intent) = runCatching { receiver.abortBroadcast() }

    private fun onBond(d: BluetoothDevice, now: Int, before: Int) {
        if (isAccessory(d.address)) return
        when {
            now == BluetoothDevice.BOND_BONDED -> {
                pairing = null
                found.remove(d.address)
                _state.value = _state.value.copy(message = t("bluetooth.paired_connecting", "d" to nameOf(d)))
                // Headphones usually connect by themselves after pairing; ask anyway, once the services are known.
                main.postDelayed({ if (!isConnected(d)) connect(d.address) }, 2_500)
            }
            now == BluetoothDevice.BOND_NONE && before == BluetoothDevice.BOND_BONDING -> {
                if (pairing?.first == d.address) pairing = null
                if (_state.value.request?.address == d.address) _state.value = _state.value.copy(request = null)
                _state.value = _state.value.copy(busy = null)
                say(t("bluetooth.pairing_with_failed_is", "d" to nameOf(d)))
            }
        }
    }

    private fun say(m: String) { _state.value = _state.value.copy(message = m) }

    private fun device(address: String): BluetoothDevice? = runCatching { adapter?.getRemoteDevice(address) }.getOrNull()

    private fun nameOf(d: BluetoothDevice): String = runCatching { d.alias ?: d.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: d.address

    private fun isConnected(d: BluetoothDevice): Boolean =
        a2dp?.getConnectionState(d) == BluetoothProfile.STATE_CONNECTED || headset?.getConnectionState(d) == BluetoothProfile.STATE_CONNECTED ||
            (runCatching { BluetoothDevice::class.java.getMethod("isConnected").invoke(d) as Boolean }.getOrDefault(false))

    private fun isAudio(d: BluetoothDevice): Boolean = runCatching {
        d.bluetoothClass?.majorDeviceClass == android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO
    }.getOrDefault(false)

    private fun batteryOf(d: BluetoothDevice): Int? = runCatching {
        (BluetoothDevice::class.java.getMethod("getBatteryLevel").invoke(d) as Int).takeIf { it in 0..100 }
    }.getOrNull()

    /** @SystemApi int connect()/disconnect() (BLUETOOTH_PRIVILEGED); null — not callable here. */
    private fun call(d: BluetoothDevice, method: String): Int? = runCatching {
        BluetoothDevice::class.java.getMethod(method).invoke(d) as Int
    }.onFailure { Log.w(TAG, "$method failed", it) }.getOrNull()

    private fun deviceOf(i: Intent): BluetoothDevice? = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)

    companion object {
        private const val TAG = "EmberBt"
        const val VISIBLE_MS = 120_000L
        private const val ACTION_BATTERY = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        private const val EXTRA_BATTERY = "android.bluetooth.device.extra.BATTERY_LEVEL"
    }
}
