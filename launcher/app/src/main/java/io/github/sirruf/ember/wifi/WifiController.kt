package io.github.sirruf.ember.wifi

import io.github.sirruf.ember.ui.t

import android.Manifest
import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.Process
import io.github.sirruf.ember.admin.R1AdminReceiver
import io.github.sirruf.ember.admin.SystemSetup
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WifiNet(val ssid: String, val level: Int, val security: WifiSecurity)
data class SavedNet(val ids: List<Int>, val ssid: String)

data class WifiState(
    val enabled: Boolean = false,
    val current: String? = null,
    val currentLevel: Int = 0,
    val found: List<WifiNet> = emptyList(),
    val saved: List<SavedNet> = emptyList(),
    /** Can add/forget networks itself: device owner or a system app (EMBER image). */
    val deviceOwner: Boolean = false,
    val message: String? = null,
)

/**
 * Wi-Fi for the launcher. As device owner it adds/removes networks itself (WifiManager.addNetwork is allowed
 * to DO); otherwise it can only suggest a network, and Android asks the person to allow it.
 */
@SuppressLint("MissingPermission")
class WifiController(private val context: Context) {
    private val wm = context.applicationContext.getSystemService(WifiManager::class.java)
    private val _state = MutableStateFlow(WifiState())
    /** Sign-in pages of Wi-Fi networks (started by the view model, watched all the time). */
    val portal = CaptivePortal(context)
    val state: StateFlow<WifiState> = _state.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = refresh()
    }

    fun start() {
        prepareAsOwner()
        context.registerReceiver(receiver, IntentFilter().apply {
            addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
        })
        refresh()
        scan()
    }

    fun stop() = runCatching { context.unregisterReceiver(receiver) }.let { }

    private fun prepareAsOwner() = R1AdminReceiver.grantOwnPermissions(context)

    private fun granted(p: String) = context.checkPermission(p, android.os.Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED

    private fun privileged() = R1AdminReceiver.isDeviceOwner(context) || SystemSetup.isSystemApp(context)

    fun refresh() {
        val owner = privileged()
        val canSee = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        @Suppress("DEPRECATION") val info = wm.connectionInfo
        val current = info?.ssid?.trim('"')?.takeIf { info.networkId != -1 && it != WifiManager.UNKNOWN_SSID.trim('<', '>') && !it.startsWith("<") }
        val found = if (canSee) runCatching {
            wm.scanResults.filter { it.SSID.isNotBlank() }
                .groupBy { it.SSID }.map { (ssid, list) -> list.maxBy { it.level }.let { WifiNet(ssid, WifiManager.calculateSignalLevel(it.level, 5), securityOf(it.capabilities)) } }
                .sortedByDescending { it.level }
        }.getOrDefault(emptyList()) else emptyList()
        @Suppress("DEPRECATION") val saved = if (owner) runCatching {
            wm.configuredNetworks.groupBy { it.SSID.trim('"') }.map { (ssid, list) -> SavedNet(list.map { it.networkId }, ssid) }
        }.getOrDefault(emptyList()) else emptyList()
        _state.value = _state.value.copy(
            enabled = wm.isWifiEnabled,
            current = current,
            currentLevel = if (current != null) WifiManager.calculateSignalLevel(info.rssi, 5) else 0,
            found = found,
            saved = saved,
            deviceOwner = owner,
            // "Подключаюсь к X…" is done once X is the current network.
            message = _state.value.message?.takeUnless { current != null && it.startsWith(t("wifi.connecting_to", "current" to current)) },
        )
    }

    /** Turn Wi-Fi on/off (allowed for device owner and system apps). */
    @Suppress("DEPRECATION")
    fun setEnabled(on: Boolean) { io.github.sirruf.ember.admin.Offline.wifi(context, on); refresh(); if (on) scan() }
    fun enable() = setEnabled(true)

    @Suppress("DEPRECATION")
    fun scan() { runCatching { wm.startScan() } }

    fun connect(c: WifiCredentials) {
        val msg = if (privileged()) connectAsOwner(c) else suggest(c)
        _state.value = _state.value.copy(message = msg)
        refresh()
    }

    @Suppress("DEPRECATION")
    private fun connectAsOwner(c: WifiCredentials): String {
        val conf = WifiConfiguration().apply {
            SSID = "\"${c.ssid}\""
            hiddenSSID = c.hidden
            when (c.security) {
                WifiSecurity.Open -> setSecurityParams(WifiConfiguration.SECURITY_TYPE_OPEN)
                WifiSecurity.Wep -> { setSecurityParams(WifiConfiguration.SECURITY_TYPE_WEP); wepKeys[0] = "\"${c.password}\""; wepTxKeyIndex = 0 }
                WifiSecurity.Wpa -> { setSecurityParams(WifiConfiguration.SECURITY_TYPE_PSK); preSharedKey = "\"${c.password}\"" }
                WifiSecurity.Sae -> { setSecurityParams(WifiConfiguration.SECURITY_TYPE_SAE); preSharedKey = "\"${c.password}\"" }
            }
        }
        // Same SSID saved before: replace it, so a new password takes effect.
        wm.configuredNetworks.filter { it.SSID == conf.SSID }.forEach { wm.removeNetwork(it.networkId) }
        val id = wm.addNetwork(conf)
        if (id == -1) return t("wifi.network_not_added")
        if (!wm.isWifiEnabled) io.github.sirruf.ember.admin.Offline.wifi(context, true)
        return if (wm.enableNetwork(id, true)) t("wifi.connecting_to_2", "ssid" to c.ssid) else t("wifi.network_saved_connection_did")
    }

    private fun suggest(c: WifiCredentials): String {
        if (c.security == WifiSecurity.Wep) return t("wifi.wep_needs_device_owner")
        val s = WifiNetworkSuggestion.Builder().setSsid(c.ssid).setIsHiddenSsid(c.hidden).apply {
            when (c.security) {
                WifiSecurity.Wpa -> setWpa2Passphrase(c.password!!)
                WifiSecurity.Sae -> setWpa3Passphrase(c.password!!)
                else -> Unit
            }
        }.build()
        val res = wm.addNetworkSuggestions(listOf(s))
        return if (res == WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS) t("wifi.network_suggested_to_the")
        else t("wifi.the_system_rejected_the", "res" to res)
    }

    @Suppress("DEPRECATION")
    fun forget(net: SavedNet) {
        val owner = privileged()
        if (owner) net.ids.forEach { wm.removeNetwork(it) } // removing one profile may take its twin with it
        val left = owner && wm.configuredNetworks.any { it.SSID.trim('"') == net.ssid }
        _state.value = _state.value.copy(message = when {
            !owner -> t("wifi.only_device_owner_can")
            left -> t("wifi.could_not_forget_everything", "ssid" to net.ssid)
            else -> t("wifi.forgotten", "ssid" to net.ssid)
        })
        refresh()
    }

    fun clearMessage() { _state.value = _state.value.copy(message = null) }

    companion object {
        fun securityOf(capabilities: String): WifiSecurity = when {
            "SAE" in capabilities && "PSK" !in capabilities -> WifiSecurity.Sae
            "PSK" in capabilities || "SAE" in capabilities -> WifiSecurity.Wpa
            "WEP" in capabilities -> WifiSecurity.Wep
            else -> WifiSecurity.Open
        }
    }
}
