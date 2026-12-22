package io.github.sirruf.ember.diag

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Settings → Data: crash reports and telemetry, each a switch, both only to our server (POST /v1/telemetry).
 * A crash is written to files/crash at once (the process is dying) and sent at the next start; with reports off
 * nothing is kept. Telemetry is one «start» event per launch: versions, battery, network — no text, voice or photos.
 */
object Diag {
    private const val PREFS = "diag"
    private const val TELEMETRY = "telemetry"
    private const val CRASHES = "crashes"
    private const val MAX_FILES = 5

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun telemetry(c: Context) = prefs(c).getBoolean(TELEMETRY, true)
    fun crashes(c: Context) = prefs(c).getBoolean(CRASHES, true)
    fun toggleTelemetry(c: Context) = (!telemetry(c)).also { prefs(c).edit().putBoolean(TELEMETRY, it).apply() }
    fun toggleCrashes(c: Context) = (!crashes(c)).also { on ->
        prefs(c).edit().putBoolean(CRASHES, on).apply()
        if (!on) dir(c).listFiles()?.forEach { it.delete() }
    }

    private fun dir(c: Context) = File(c.filesDir, "crash")

    /** Before anything else in the process: a crash leaves a file, then the system handler does its usual. */
    fun install(c: Context) {
        val app = c.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, previous))
    }

    private class Handler(val app: Context, val previous: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            runCatching {
                if (crashes(app)) {
                    val d = dir(app).apply { mkdirs() }
                    val o = JSONObject().put("t", "crash").put("at", System.currentTimeMillis()).put("thread", t.name)
                        .put("launcher", version(app)).put("os", osVersion()).put("stack", e.stackTraceToString().take(16_000))
                    File(d, "${System.currentTimeMillis()}.json").writeText(o.toString())
                    d.listFiles()?.sortedBy { it.name }?.dropLast(MAX_FILES)?.forEach { it.delete() }
                }
            }
            previous?.uncaughtException(t, e)
        }
    }

    /** What to send now: saved crashes (if on) and a start event (if on). [files] are deleted after a good send. */
    fun pending(c: Context, battery: Int?, network: String): Pair<JSONArray, List<File>> {
        val events = JSONArray()
        val files = if (crashes(c)) dir(c).listFiles()?.sortedBy { it.name }.orEmpty() else emptyList()
        files.forEach { f -> runCatching { events.put(JSONObject(f.readText())) } }
        if (telemetry(c)) events.put(JSONObject().put("t", "start").put("at", System.currentTimeMillis())
            .put("launcher", version(c)).put("os", osVersion()).put("model", android.os.Build.MODEL)
            .put("battery", battery ?: JSONObject.NULL).put("net", network))
        return events to files
    }

    private fun version(c: Context) = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "?"
    private fun osVersion(): String = listOf("ro.ember.version", "ro.EMBER.version").firstNotNullOfOrNull { k ->
        runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, k) as String }.getOrNull()?.takeIf { it.isNotEmpty() }
    } ?: "android-${android.os.Build.VERSION.RELEASE}"
}
