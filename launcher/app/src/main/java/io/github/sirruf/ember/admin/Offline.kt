package io.github.sirruf.ember.admin

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * «Без сети» in the quick panel: Wi-Fi and mobile data off together, then back as they were. Bluetooth stays
 * (headphones, MESH). Also remembers that Wi-Fi was turned off on purpose, so a restart does not turn it on.
 */
object Offline {
    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on

    private fun prefs(c: Context) = c.getSharedPreferences("r1-net", Context.MODE_PRIVATE)
    private fun wm(c: Context) = c.applicationContext.getSystemService(WifiManager::class.java)

    fun init(c: Context) { _on.value = prefs(c).getBoolean("offline", false) }

    fun wifiWanted(c: Context): Boolean = prefs(c).getBoolean("wifi", true)

    /** What comes back: as it was; when neither was on, Wi-Fi, or the switch would do nothing. */
    fun back(wifi: Boolean, data: Boolean): Pair<Boolean, Boolean> = (wifi || !data) to data

    /** False when mobile data could not be switched (an image without the permission). */
    fun set(c: Context, on: Boolean): Boolean {
        if (on == _on.value) return true
        val p = prefs(c)
        if (on) {
            val data = Cellular.dataOn(c)
            p.edit().putBoolean("offline", true).putBoolean("wifi_was", wm(c).isWifiEnabled).putBoolean("data_was", data).apply()
            _on.value = true
            wifi(c, false)
            return !data || Cellular.setData(c, false) != null
        }
        val (wifi, data) = back(p.getBoolean("wifi_was", true), p.getBoolean("data_was", true))
        end(c)
        if (wifi) wifi(c, true)
        return !data || Cellular.setData(c, true) != null
    }

    /** Wi-Fi switched by the person; on — «Без сети» is over, and mobile data comes back if it was on. */
    @Suppress("DEPRECATION")
    fun wifi(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("wifi", on).apply()
        runCatching { if (wm(c).isWifiEnabled != on) wm(c).isWifiEnabled = on }
        if (on && _on.value) { end(c); if (prefs(c).getBoolean("data_was", true)) Cellular.setData(c, true) }
    }

    /** Mobile data turned on in Settings: «Без сети» is over, Wi-Fi stays as it is. */
    fun dataOn(c: Context) { if (_on.value) end(c) }

    private fun end(c: Context) { prefs(c).edit().putBoolean("offline", false).apply(); _on.value = false }
}
