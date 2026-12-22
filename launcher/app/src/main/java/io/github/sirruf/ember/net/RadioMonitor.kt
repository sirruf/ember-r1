package io.github.sirruf.ember.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

enum class DataVia { Wifi, Cell, None }

/** Signal for the status strip. Levels 0..4; null — no such radio right now (Wi-Fi off, no SIM). */
data class Radio(
    val wifi: Int? = null,
    val cell: Int? = null,
    val via: DataVia = DataVia.None,
    /** Network name as the phone shows it ("MegaFon", "Beeline"); null without SIM/service. */
    val operator: String? = null,
    /** "5G", "4G+", "4G", "3G", "2G"; null when unknown. */
    val gen: String? = null,
    /** A SIM is in and the modem is on (it may still have no service: then [cell] and [operator] are null). */
    val sim: Boolean = false,
    /** IMEI, ICCID, the SIM's number ([io.github.sirruf.ember.admin.SimInfo]); null — unknown. */
    val imei: String? = null,
    val iccid: String? = null,
    val number: String? = null,
)

/** Wi-Fi from network callbacks (RSSI), cellular from TelephonyCallback (no permission needed for the level). */
@android.annotation.SuppressLint("MissingPermission", "HardwareIds")
class RadioMonitor(private val context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val tm = context.getSystemService(TelephonyManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()
    private val _radio = MutableStateFlow(Radio())
    val radio: StateFlow<Radio> = _radio.asStateFlow()

    private val wifiNets = mutableMapOf<Network, Int>()
    @Volatile private var inService = false

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val rssi = (caps.transportInfo as? WifiInfo)?.rssi ?: caps.signalStrength
            synchronized(wifiNets) { wifiNets[network] = rssiToLevel(rssi) }
            publishWifi()
        }
        override fun onLost(network: Network) {
            synchronized(wifiNets) { wifiNets.remove(network) }
            publishWifi()
        }
    }

    private val defaultCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val via = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> DataVia.Wifi
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> DataVia.Cell
                else -> DataVia.None
            }
            _radio.update { it.copy(via = via) }
        }
        override fun onLost(network: Network) = _radio.update { it.copy(via = DataVia.None) }
    }

    // Level and display info need no permission (Android 12+); the operator name comes from TelephonyManager.
    private val cellCallback = object : TelephonyCallback(),
        TelephonyCallback.SignalStrengthsListener, TelephonyCallback.DisplayInfoListener, TelephonyCallback.ServiceStateListener {
        override fun onSignalStrengthsChanged(ss: SignalStrength) {
            val sim = hasSim()
            _radio.update { it.copy(cell = if (sim && inService) ss.level.coerceIn(0, 4) else null) }
        }
        override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) {
            _radio.update { it.copy(gen = generation(info.networkType, info.overrideNetworkType)) }
        }
        override fun onServiceStateChanged(state: ServiceState) {
            inService = state.state == ServiceState.STATE_IN_SERVICE
            val sim = hasSim() && state.state != ServiceState.STATE_POWER_OFF
            // A SIM put in later or swapped: its IDs (and the number) are read again once it is there.
            if (sim && _radio.value.iccid == null) readIds()
            if (!hasSim()) _radio.update { it.copy(iccid = null, number = null) }
            _radio.update { it.copy(sim = sim, operator = if (inService) operatorName() else null, gen = if (inService) it.gen else null, cell = if (inService) it.cell else null) }
        }
    }

    private fun operatorName(): String? = tm?.networkOperatorName?.trim()?.takeIf { it.isNotEmpty() }

    private fun hasSim() = tm?.simState == TelephonyManager.SIM_STATE_READY

    private fun publishWifi() {
        val best = synchronized(wifiNets) { wifiNets.values.maxOrNull() }
        _radio.update { it.copy(wifi = best) }
    }

    private fun readIds() {
        val c = context
        _radio.update { it.copy(imei = io.github.sirruf.ember.admin.SimInfo.imei(c), iccid = io.github.sirruf.ember.admin.SimInfo.iccid(c), number = io.github.sirruf.ember.admin.SimInfo.number(c)) }
    }

    fun start() {
        readIds()
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiCallback)
            cm.registerDefaultNetworkCallback(defaultCallback)
        }
        // Always: a SIM put in after the start is seen through its service state (the level needs no permission).
        if (tm != null) runCatching { tm.registerTelephonyCallback(executor, cellCallback) }
        _radio.update { it.copy(sim = hasSim()) }
    }

    fun stop() {
        runCatching { cm.unregisterNetworkCallback(wifiCallback) }
        runCatching { cm.unregisterNetworkCallback(defaultCallback) }
        runCatching { tm?.unregisterTelephonyCallback(cellCallback) }
        executor.shutdown()
    }

    companion object {
        /** Like the phone's status bar: NR → 5G, LTE with carrier aggregation → 4G+, … */
        fun generation(networkType: Int, override: Int): String? = when {
            override == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA ||
                override == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> "5G"
            networkType == TelephonyManager.NETWORK_TYPE_NR -> "5G"
            override == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA ||
                override == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO -> "4G+"
            networkType == TelephonyManager.NETWORK_TYPE_LTE || networkType == TelephonyManager.NETWORK_TYPE_IWLAN -> "4G"
            networkType in setOf(
                TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA,
                TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_TD_SCDMA,
                TelephonyManager.NETWORK_TYPE_EVDO_0, TelephonyManager.NETWORK_TYPE_EVDO_A, TelephonyManager.NETWORK_TYPE_EVDO_B,
            ) -> "3G"
            networkType in setOf(
                TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GSM,
                TelephonyManager.NETWORK_TYPE_CDMA, TelephonyManager.NETWORK_TYPE_1xRTT,
            ) -> "2G"
            else -> null
        }

        /** RSSI dBm → 0..4, close to Android's own 5-level scale. */
        fun rssiToLevel(rssi: Int): Int = when {
            rssi == Int.MIN_VALUE || rssi <= -100 -> 0
            rssi >= -55 -> 4
            rssi >= -66 -> 3
            rssi >= -77 -> 2
            rssi >= -88 -> 1
            else -> 0
        }
    }
}
