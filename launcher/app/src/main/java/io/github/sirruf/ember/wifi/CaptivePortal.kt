package io.github.sirruf.ember.wifi

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A Wi-Fi network without internet. [confirmed] — it really sends to its sign-in page (hotel, café, airport), and the
 * sign-in is offered; otherwise there simply is no internet, and the page is only a row in the Wi-Fi settings.
 */
data class Portal(val network: Network, val ssid: String?, val url: String, val confirmed: Boolean)

/** What the network answered to a plain «are we online». */
enum class Probe {
    Open, Login, None;
    companion object {
        /** 204 (or an empty 200, as Android counts it) — the internet; another page or a redirect — the sign-in. */
        fun of(code: Int, length: Long): Probe = when {
            code == 204 || code == 200 && length == 0L -> Open
            code in 200..399 || code == 511 -> Login
            else -> None
        }
    }
}

/**
 * Is the sign-in needed? A network that remembers the R1 (Starbucks) also shows its page for the first seconds and then
 * lets in by itself, so one answer is not enough: [SURE] in a row are.
 */
data class PortalDoubt(val logins: Int = 0, val asked: Int = 0, /** No answer, in a row. */ val silent: Int = 0) {
    fun plus(p: Probe): PortalDoubt = PortalDoubt(when (p) { Probe.Login -> logins + 1; Probe.Open -> 0; Probe.None -> logins }, asked + 1, if (p == Probe.None) silent + 1 else 0)
    /** [android] — the system found a portal itself: enough when the network answers nothing to us. */
    fun needed(android: Boolean): Boolean = logins >= SURE || android && silent >= SURE
    /** The first answers come quickly, then rarer and rarer. */
    fun wait(): Long = when { asked < SURE -> 3_000L; asked < 10 -> 10_000L; else -> 60_000L }
    companion object { const val SURE = 3 }
}

/**
 * Watches Wi-Fi networks for a captive portal. Android finds it (NetworkMonitor) but only says so in a system
 * notification, and EMBER has no notification shade: the launcher shows the sign-in itself (PortalScreen).
 */
class CaptivePortal(private val context: Context) {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow<Portal?>(null)
    val state: StateFlow<Portal?> = _state.asStateFlow()

    private class Net(var caps: NetworkCapabilities? = null, var link: LinkProperties? = null) {
        var doubt = PortalDoubt(); var askAt = 0L; var asking = false
    }
    private val nets = LinkedHashMap<Network, Net>()

    private val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
        override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) = edit(n) { caps = c }
        override fun onLinkPropertiesChanged(n: Network, l: LinkProperties) = edit(n) { link = l }
        override fun onLost(n: Network) { main.post { nets.remove(n); update() } }
    }

    private fun edit(n: Network, f: Net.() -> Unit) { main.post { nets.getOrPut(n) { Net() }.f(); update() } }

    private var started = false

    @SuppressLint("MissingPermission")
    fun start() {
        if (started) return
        started = true
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
        }
    }

    /** Ask Android to check the network again (after a page of the portal loaded: maybe that was the sign-in). */
    fun recheck(n: Network) { runCatching { cm.reportNetworkConnectivity(n, true) } }

    private fun update() {
        val now = SystemClock.elapsedRealtime()
        var next = Long.MAX_VALUE
        val found = nets.entries.firstNotNullOfOrNull { (n, net) ->
            val c = net.caps ?: return@firstNotNullOfOrNull null
            if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) { net.doubt = PortalDoubt(); net.askAt = 0; return@firstNotNullOfOrNull null }
            if (net.askAt == 0L) net.askAt = now + 1_000 // a moment for Android's own check
            if (!net.asking && now >= net.askAt) ask(n, net)
            if (!net.asking) next = minOf(next, net.askAt)
            val sure = net.doubt.needed(c.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL))
            if (sure || net.doubt.asked >= PortalDoubt.SURE) Portal(n, ssidOf(c), userPortalUrl(net.link) ?: probeUrl(), confirmed = sure) else null
        }
        _state.value = found
        main.removeCallbacks(tick)
        if (next != Long.MAX_VALUE) main.postDelayed(tick, (next - now).coerceAtLeast(200))
    }

    private val tick = Runnable { update() }

    /** Asks over this very network, whatever the default one is. */
    private fun ask(n: Network, net: Net) {
        net.asking = true
        val url = probeUrl()
        kotlin.concurrent.thread(name = "portal-probe") {
            val got = runCatching {
                val c = n.openConnection(java.net.URL(url)) as java.net.HttpURLConnection
                try {
                    c.instanceFollowRedirects = false; c.useCaches = false; c.connectTimeout = 5_000; c.readTimeout = 5_000
                    Probe.of(c.responseCode, c.contentLengthLong)
                } finally { c.disconnect() }
            }.getOrDefault(Probe.None)
            main.post {
                net.asking = false
                net.doubt = net.doubt.plus(got)
                net.askAt = SystemClock.elapsedRealtime() + net.doubt.wait()
                if (nets[n] === net) { if (got == Probe.Open) recheck(n); update() }
            }
        }
    }

    /** The URL Android itself checks the internet with (the firmware may set its own); a portal redirects it to sign-in. */
    private fun probeUrl(): String =
        runCatching { android.provider.Settings.Global.getString(context.contentResolver, "captive_portal_http_url") }.getOrNull()
            ?.takeIf { it.startsWith("http://") } ?: PROBE

    /** RFC 8910 sign-in URL the network announced (DHCP/RA), if any. A @SystemApi: reflection, the launcher is a platform app. */
    private fun userPortalUrl(link: LinkProperties?): String? = runCatching {
        val data = LinkProperties::class.java.getMethod("getCaptivePortalData").invoke(link ?: return null) ?: return null
        data.javaClass.getMethod("getUserPortalUrl").invoke(data)?.toString()?.takeIf { it.startsWith("http") }
    }.getOrNull()

    private fun ssidOf(c: NetworkCapabilities): String? =
        (c.transportInfo as? WifiInfo)?.ssid?.trim('"')?.takeUnless { it.isBlank() || it.startsWith("<") }

    companion object {
        /** Android's own probe: a portal answers it with a redirect to its sign-in page, the internet with 204. */
        const val PROBE = "http://connectivitycheck.gstatic.com/generate_204"
    }
}
