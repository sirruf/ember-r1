package io.github.sirruf.ember.netrunner

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SignalKind(val mark: String) { Wifi("≋"), Ble("ᛒ"), Tag("◉"), Mesh("◆"), Air("∿") }

/** One thing on the air: [id] is stable (BSSID, BLE address, MESH node), [rssi] in dBm (MESH: SNR, dB). */
data class Signal(
    val id: String, val kind: SignalKind, val name: String, val rssi: Int, val seen: Long,
    /** Wi-Fi: channel and security; BLE: a short type; MESH: hops. */
    val detail: String = "",
    /** Smoothed strength for the hunt: one reading jumps ±10 dB. */
    val smooth: Float = rssi.toFloat(),
)

/**
 * «Нетраннер»: what is around — Wi-Fi networks, Bluetooth devices (BLE adverts) — with their strength, live while the
 * screen is open. MESH nodes come from the MESH client ([Netrunner.mesh]). Stops scanning when the screen closes.
 */
class Netrunner(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val bt = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private val seen = HashMap<String, Signal>()
    private val _signals = MutableStateFlow<List<Signal>>(emptyList())
    val signals: StateFlow<List<Signal>> = _signals.asStateFlow()
    private var running = false
    val isRunning: Boolean get() = running

    private val scanCb = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(type: Int, r: ScanResult) {
            val d = r.device
            val rec = r.scanRecord
            Trackers.of(rec?.getManufacturerSpecificData(0x004C), rec?.serviceData?.mapKeys { it.key.uuid }, rec?.serviceUuids?.map { it.uuid })?.let { t ->
                put(Signal(d.address, if (t.tag) SignalKind.Tag else SignalKind.Ble, t.name, r.rssi, System.currentTimeMillis(), t.detail + " · " + d.address.takeLast(5)))
                return
            }
            val name = rec?.deviceName?.takeIf { it.isNotBlank() } ?: runCatching { d.name }.getOrNull()?.takeIf { it.isNotBlank() }
            put(Signal(d.address, SignalKind.Ble, name ?: d.address.takeLast(8), r.rssi, System.currentTimeMillis(),
                if (name == null) "BLE" else "BLE · " + d.address.takeLast(5)))
        }
    }

    private val wifiRx = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(c: Context, i: Intent) {
            val now = System.currentTimeMillis()
            runCatching { wm.scanResults }.getOrNull()?.forEach { r ->
                @Suppress("DEPRECATION") val ssid = r.SSID.takeIf { it.isNotBlank() } ?: io.github.sirruf.ember.ui.t("netrunner.hidden")
                val ch = channel(r.frequency)
                val sec = if (r.capabilities.contains("WPA") || r.capabilities.contains("WEP") || r.capabilities.contains("SAE")) io.github.sirruf.ember.ui.t("netrunner.password") else io.github.sirruf.ember.ui.t("netrunner.open")
                put(Signal(r.BSSID, SignalKind.Wifi, ssid, r.level, now, "CH $ch · $sec"))
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            runCatching { wm.startScan() } // the system throttles this; results also arrive from others' scans
            prune()
            main.postDelayed(this, 8_000)
        }
    }

    private fun put(s: Signal) = synchronized(seen) {
        val old = seen[s.id]
        seen[s.id] = s.copy(smooth = old?.let { it.smooth * 0.6f + s.rssi * 0.4f } ?: s.rssi.toFloat())
        publish()
    }

    private fun prune() = synchronized(seen) {
        val now = System.currentTimeMillis()
        // Android lets an app scan Wi-Fi only a few times in two minutes: keep a network for longer than that.
        seen.values.removeAll { now - it.seen > if (it.kind == SignalKind.Wifi) 150_000 else 30_000 }
        publish()
    }

    /** Trackers first (the reason to open this), then by strength. */
    private fun publish() { _signals.value = seen.values.sortedWith(compareBy<Signal> { it.kind != SignalKind.Tag }.thenByDescending { it.rssi }) }

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        runCatching { bt?.bluetoothLeScanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb) }
        app.registerReceiver(wifiRx, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
        wifiRx.onReceive(app, Intent()) // the last results at once
        main.post(tick)
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        if (!running) return
        running = false
        main.removeCallbacks(tick)
        runCatching { bt?.bluetoothLeScanner?.stopScan(scanCb) }
        runCatching { app.unregisterReceiver(wifiRx) }
    }

    companion object {
        /**
         * The order on screen: rows keep their places between updates (a list that re-sorts every second jumps),
         * gone ones drop out, new ones join at the end (a new tracker at the end of the trackers). [resort] takes
         * the fresh order (tags first, then strength) — now and then, when the wheel is resting.
         */
        fun arrange(shown: List<String>, now: List<Signal>, resort: Boolean): List<Signal> {
            if (resort || shown.isEmpty()) return now
            val byId = now.associateBy { it.id }
            val kept = shown.mapNotNull { byId[it] }.toMutableList()
            val known = shown.toHashSet()
            for (s in now) {
                if (s.id in known) continue
                if (s.kind == SignalKind.Tag) kept.add(kept.indexOfLast { it.kind == SignalKind.Tag } + 1, s) else kept.add(s)
            }
            return kept
        }

        fun channel(mhz: Int): Int = when {
            mhz == 2484 -> 14
            mhz in 2412..2472 -> (mhz - 2407) / 5
            mhz in 5000..5900 -> (mhz - 5000) / 5
            mhz in 5925..7125 -> (mhz - 5950) / 5
            else -> 0
        }

        /** 0–10 cells for a strength: −95 dBm → 0, −35 dBm → 10 (MESH SNR: −20 dB → 0, +10 dB → 10). */
        fun cells(s: Signal): Int = if (s.kind == SignalKind.Mesh) ((s.smooth + 20) / 3).toInt().coerceIn(0, 10)
            else ((s.smooth + 95) / 6).toInt().coerceIn(0, 10)

        /** Beep gap for the hunt: the closer, the faster (150 ms … 1.5 s). */
        fun beepMs(s: Signal): Long = (1500 - cells(s) * 135).toLong().coerceIn(150, 1500)
    }
}
