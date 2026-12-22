package io.github.sirruf.ember.admin

import android.content.Context
import android.telephony.ServiceState
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log

/**
 * Settings → Связь: the modem, mobile data and data roaming. All three need MODIFY_PHONE_STATE, a privileged
 * permission the image allows from EMBER 0.1.9 (privapp allowlist); on older images every setter returns null.
 *
 * The modem switch is ours to remember: the system turns the radio back on at boot, so [apply] turns it off
 * again when the launcher starts. A modem without a working SIM searches for a network all the time — the
 * biggest drain while the screen is off.
 */
object Cellular {
    private const val TAG = "EmberCell"

    private fun tm(c: Context) = c.getSystemService(TelephonyManager::class.java)
    private fun prefs(c: Context) = c.getSharedPreferences("cell", Context.MODE_PRIVATE)

    fun modemOn(c: Context): Boolean = prefs(c).getBoolean("modem", true)

    /** The new state, or null when the system refused (an image without the permission). */
    fun setModem(c: Context, on: Boolean): Boolean? = runCatching {
        radio(c, on)
        prefs(c).edit().putBoolean("modem", on).apply()
        on
    }.onFailure { Log.w(TAG, "modem $on", it) }.getOrNull()

    /** At launcher start: keep the modem off if it was turned off. */
    fun apply(c: Context) {
        if (!modemOn(c)) runCatching { radio(c, false) }.onFailure { Log.w(TAG, "modem off at start", it) }
    }

    /**
     * [apply], and again whenever the radio comes on while the switch says off: at boot the phone service
     * powers the radio up after the launcher has started (and would undo an earlier [apply]).
     */
    fun watch(c: Context) {
        apply(c)
        runCatching {
            tm(c).registerTelephonyCallback(c.mainExecutor, object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
                override fun onServiceStateChanged(s: ServiceState) {
                    if (!modemOn(c) && s.state != ServiceState.STATE_POWER_OFF) { Log.i(TAG, "radio came on, off again"); apply(c) }
                }
            })
        }.onFailure { Log.w(TAG, "watch", it) }
    }

    fun dataOn(c: Context): Boolean = runCatching { tm(c).isDataEnabled }.getOrDefault(true)

    @Suppress("DEPRECATION")
    fun setData(c: Context, on: Boolean): Boolean? = runCatching {
        // Without the permission the system drops the call and says nothing.
        check(c.checkSelfPermission(android.Manifest.permission.MODIFY_PHONE_STATE) == android.content.pm.PackageManager.PERMISSION_GRANTED) { "no permission" }
        tm(c).setDataEnabled(on); on }
        .onFailure { Log.w(TAG, "data $on", it) }.getOrNull()

    fun roamingOn(c: Context): Boolean = runCatching { tm(c).isDataRoamingEnabled }.getOrDefault(false)

    /** setDataRoamingEnabled is a system API: reflection (a privileged app may call it). */
    fun setRoaming(c: Context, on: Boolean): Boolean? = runCatching {
        val t = tm(c)
        t.javaClass.getMethod("setDataRoamingEnabled", Boolean::class.javaPrimitiveType).invoke(t, on)
        on
    }.onFailure { Log.w(TAG, "roaming $on", it) }.getOrNull()

    /** setRadioEnabled / setRadioPower (system API, Android 13); a false answer is a refusal too. */
    private fun radio(c: Context, on: Boolean) {
        val t = tm(c)
        val m = runCatching { t.javaClass.getMethod("setRadioEnabled", Boolean::class.javaPrimitiveType) }.getOrNull()
            ?: t.javaClass.getMethod("setRadioPower", Boolean::class.javaPrimitiveType)
        val r = try { m.invoke(t, on) } catch (e: java.lang.reflect.InvocationTargetException) { throw e.targetException ?: e }
        check(r != false) { "radio refused" }
    }
}
