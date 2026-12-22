package io.github.sirruf.ember.admin

import android.annotation.SuppressLint
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.telephony.TelephonyManager
import android.util.Log

/**
 * Settings → Связь → Трафик: mobile data used since the last reset, from the system's own counters (they survive a
 * restart). Needs READ_NETWORK_USAGE_HISTORY (EMBER 0.1.10+); the first look starts the count.
 */
@SuppressLint("MissingPermission", "HardwareIds")
object Traffic {
    private const val TAG = "EmberTraffic"
    private fun prefs(c: Context) = c.getSharedPreferences("traffic", Context.MODE_PRIVATE)

    /** When the count started (ms). */
    fun since(c: Context): Long = prefs(c).getLong("since", 0L).takeIf { it > 0 } ?: reset(c)

    fun reset(c: Context): Long = System.currentTimeMillis().also { prefs(c).edit().putLong("since", it).apply() }

    /** Bytes in and out over mobile data since [since]; null — the system does not tell us (an older image). */
    fun used(c: Context): Long? = runCatching {
        val nsm = c.getSystemService(NetworkStatsManager::class.java)
        val imsi = runCatching { c.getSystemService(TelephonyManager::class.java)?.subscriberId }.getOrNull()
        @Suppress("DEPRECATION")
        val b = nsm.querySummaryForDevice(ConnectivityManager.TYPE_MOBILE, imsi, since(c), System.currentTimeMillis() + 60_000)
        b.rxBytes + b.txBytes
    }.onFailure { Log.w(TAG, "used", it) }.getOrNull()
}
