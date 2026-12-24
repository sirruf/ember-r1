package io.github.sirruf.ember.admin

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log

/**
 * EMBER keeps a few system switches on. The launcher lives in /system/priv-app with WRITE_SECURE_SETTINGS
 * (privapp allowlist in the image), so it needs no device owner for this:
 *  - USB debugging: something in the stock system turns adb_enabled off after boot; we turn it back on;
 *  - location on (Wi-Fi scan results need it), Wi-Fi on;
 *  - setup marked done: EMBER 0.2's image has no setup wizard (the launcher is the first screen), and until
 *    device_provisioned and user_setup_complete are 1 Android holds back heads-up notifications, some intents
 *    and the quick settings.
 */
object SystemSetup {
    private const val TAG = "EmberSetup"
    private var watching = false

    fun isSystemApp(context: Context): Boolean =
        context.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

    fun canWriteSecure(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun prefs(context: Context) = context.getSharedPreferences("r1-settings", Context.MODE_PRIVATE)

    /** The person's choice (Settings → About → USB debugging); the watchdog keeps adb as they want it. */
    fun adbWanted(context: Context): Boolean = prefs(context).getBoolean("adb_wanted", true)

    /** Toggle from the About page. Returns the new state, or null without WRITE_SECURE_SETTINGS. */
    fun toggleAdb(context: Context): Boolean? {
        val app = context.applicationContext
        if (!canWriteSecure(app)) return null
        val want = !adbEnabled(app)
        prefs(app).edit().putBoolean("adb_wanted", want).apply()
        runCatching { Settings.Global.putInt(app.contentResolver, Settings.Global.ADB_ENABLED, if (want) 1 else 0) }
        return want
    }

    fun adbEnabled(context: Context): Boolean = Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1

    fun run(context: Context) {
        val app = context.applicationContext
        if (canWriteSecure(app)) {
            val cr = app.contentResolver
            runCatching { Settings.Global.putInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1) }
            runCatching {
                if (Settings.Global.getInt(cr, Settings.Global.DEVICE_PROVISIONED, 0) != 1) Settings.Global.putInt(cr, Settings.Global.DEVICE_PROVISIONED, 1)
                if (Settings.Secure.getInt(cr, "user_setup_complete", 0) != 1) Settings.Secure.putInt(cr, "user_setup_complete", 1)
            }.onFailure { Log.w(TAG, "provisioned: $it") }
            ensureAdb(app)
            ensureKeyboard(app)
            // Windows do not slide in over a white backdrop: the launcher draws its own power-on (ui/PowerOn.kt).
            runCatching { if (Settings.Global.getFloat(cr, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) != 0f) Settings.Global.putFloat(cr, Settings.Global.TRANSITION_ANIMATION_SCALE, 0f) }
            @Suppress("DEPRECATION")
            runCatching {
                if (Settings.Secure.getInt(cr, Settings.Secure.LOCATION_MODE, 0) == Settings.Secure.LOCATION_MODE_OFF) {
                    Settings.Secure.putInt(cr, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_HIGH_ACCURACY)
                }
            }.onFailure { Log.w(TAG, "location: $it") }
            if (!watching) {
                watching = true
                cr.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ADB_ENABLED), false,
                    object : ContentObserver(Handler(Looper.getMainLooper())) {
                        override fun onChange(selfChange: Boolean) = ensureAdb(app)
                    })
            }
        }
        if (isSystemApp(app) || R1AdminReceiver.isDeviceOwner(app)) {
            val wm = app.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            if (Offline.wifiWanted(app)) runCatching { if (!wm.isWifiEnabled) wm.isWifiEnabled = true }.onFailure { Log.w(TAG, "wifi: $it") }
        }
    }

    /**
     * A keyboard for text fields outside the launcher (a Wi-Fi sign-in page, Android's own screens). The EMBER 0.2 image
     * has AnySoftKeyboard but no LatinIME, and Android enables no keyboard by itself then: after a reset none was on and
     * a portal's form could not be filled (2026-12-23). When the current one is missing, AnySoftKeyboard (or else the
     * first system keyboard) is enabled and made the default; a keyboard the user picked stays.
     */
    internal fun ensureKeyboard(context: Context) = runCatching {
        val imm = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java) ?: return@runCatching
        val ids = imm.inputMethodList.map { it.id }
        val cr = context.contentResolver
        val cur = Settings.Secure.getString(cr, Settings.Secure.DEFAULT_INPUT_METHOD)
        if (cur != null && cur in ids) return@runCatching
        val pick = pickKeyboard(ids) ?: return@runCatching
        val enabled = Settings.Secure.getString(cr, Settings.Secure.ENABLED_INPUT_METHODS).orEmpty()
        Settings.Secure.putString(cr, Settings.Secure.ENABLED_INPUT_METHODS, withKeyboard(enabled, pick))
        Settings.Secure.putString(cr, Settings.Secure.DEFAULT_INPUT_METHOD, pick)
        Log.i(TAG, "keyboard: $pick")
    }.onFailure { Log.w(TAG, "keyboard: $it") }

    internal const val ASK = "com.menny.android.anysoftkeyboard/.SoftKeyboard"

    /** AnySoftKeyboard when it is there, else the first keyboard Android lists (null — none at all). */
    internal fun pickKeyboard(ids: List<String>): String? = ids.firstOrNull { it == ASK } ?: ids.firstOrNull()

    /** ENABLED_INPUT_METHODS («id;subtype:id») with [id] in it, the others kept. */
    internal fun withKeyboard(enabled: String, id: String): String {
        val parts = enabled.split(':').filter { it.isNotBlank() }
        return if (parts.any { it.substringBefore(';') == id }) parts.joinToString(":") else (parts + id).joinToString(":")
    }

    private fun ensureAdb(context: Context) {
        if (adbEnabled(context) || !adbWanted(context)) return
        Log.i(TAG, "adb_enabled was 0, turning it back on")
        runCatching { Settings.Global.putInt(context.contentResolver, Settings.Global.ADB_ENABLED, 1) }
            .onFailure { Log.w(TAG, "adb: $it") }
    }

    /** Time zone follows the network (NITZ from the SIM) or, without a SIM, location if the system offers it. */
    fun autoTimeZone(c: Context): Boolean =
        Settings.Global.getInt(c.contentResolver, Settings.Global.AUTO_TIME_ZONE, 1) == 1

    /** Flip automatic time zone (and time with it). Null without WRITE_SECURE_SETTINGS. */
    fun toggleAutoTimeZone(c: Context): Boolean? = runCatching {
        val on = !autoTimeZone(c)
        Settings.Global.putInt(c.contentResolver, Settings.Global.AUTO_TIME_ZONE, if (on) 1 else 0)
        Settings.Global.putInt(c.contentResolver, Settings.Global.AUTO_TIME, if (on) 1 else 0)
        if (on) runCatching { Settings.Secure.putInt(c.contentResolver, "location_time_zone_detection_enabled", 1) }
        on
    }.getOrNull()

    /** Screen sleep steps for Settings → Display & time. */
    val SLEEP_STEPS = listOf(15_000, 30_000, 60_000, 120_000, 300_000, 600_000)

    fun screenTimeout(c: Context): Int = Settings.System.getInt(c.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, 60_000)

    /** Next step (wraps). Null when the system refuses (no WRITE_SETTINGS). */
    fun nextScreenTimeout(c: Context): Int? = runCatching {
        val cur = screenTimeout(c)
        val next = SLEEP_STEPS.firstOrNull { it > cur } ?: SLEEP_STEPS.first()
        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, next)
        next
    }.getOrNull()

    fun sleepLabel(ms: Int): String = if (ms < 60_000) "${ms / 1000} " + io.github.sirruf.ember.ui.t("systemsetup.s") else "${ms / 60_000} " + io.github.sirruf.ember.ui.t("systemsetup.min")
}
