package io.github.sirruf.ember.update

import android.content.Context
import android.os.PowerManager
import android.os.UpdateEngine
import android.os.UpdateEngineCallback
import io.github.sirruf.ember.net.R1Client
import io.github.sirruf.ember.ui.t
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Where a system update is. */
sealed interface OsState {
    /** Nothing going on; [blocked] says why updates cannot work on this build (null: they can). */
    data class Idle(val blocked: String? = null) : OsState
    data object Checking : OsState
    data class UpToDate(val version: String) : OsState
    data class Downloading(val version: String, val percent: Int) : OsState
    /** update_engine writes the other slot (verify → write → finalize), [percent] of its own stage. */
    data class Applying(val version: String, val stage: String, val percent: Int) : OsState
    /** Written; the next boot starts the new system (and falls back to this one if it does not come up). */
    data class NeedsReboot(val version: String) : OsState
    data class Failed(val reason: String) : OsState
}

/**
 * EMBER system updates over the air, A/B with update_engine.
 *
 * GET /v1/os → version, SHA-256, size and payload header lines; GET /v1/os/payload → /data/ota_package (the
 * launcher reaches it as platform_app with gid cache, EMBER 0.1.5+); the SHA-256 is checked here, then
 * update_engine checks the payload signature against the EMBER key in otacerts.zip and writes the inactive
 * slot while the device keeps working. A reboot switches slots; a failed boot falls back by itself.
 */
/** «0.1.12» is newer than «0.1.9»; an unknown running version («?») takes any well-formed offer. */
internal fun osNewer(offered: String, running: String): Boolean {
    fun parts(v: String) = v.trim().split('.').map { it.toIntOrNull() }
    val o = parts(offered)
    if (o.isEmpty() || o.any { it == null }) return false
    val r = parts(running)
    if (r.any { it == null }) return true
    for (i in 0 until maxOf(o.size, r.size)) {
        val a = o.getOrNull(i) ?: 0
        val b = r.getOrNull(i) ?: 0
        if (a != b) return a > b
    }
    return false
}

class OsUpdater(private val context: Context, private val client: R1Client) {
    private val _state = MutableStateFlow<OsState>(OsState.Idle(blockedReason()))
    val state: StateFlow<OsState> = _state.asStateFlow()

    /** The running system, «0.1.5». */
    val version: String get() = prop("ro.ember.version") ?: "?"
    private var target: String = ""

    private val engine: UpdateEngine? by lazy { runCatching { UpdateEngine() }.getOrNull() }
    private var bound = false

    private val callback = object : UpdateEngineCallback() {
        override fun onStatusUpdate(status: Int, percent: Float) {
            val p = (percent * 100).toInt().coerceIn(0, 100)
            val v = target.ifBlank { t("osupdater.new") }
            _state.value = when (status) {
                DOWNLOADING -> OsState.Applying(v, t("osupdater.writing"), p)
                VERIFYING -> OsState.Applying(v, t("osupdater.verifying"), p)
                FINALIZING -> OsState.Applying(v, t("osupdater.finishing"), p)
                UPDATED_NEED_REBOOT -> OsState.NeedsReboot(v)
                else -> _state.value
            }
        }

        override fun onPayloadApplicationComplete(errorCode: Int) {
            _state.value = if (errorCode == SUCCESS || errorCode == UPDATED_BUT_NOT_ACTIVE) OsState.NeedsReboot(target.ifBlank { "?" })
            else OsState.Failed(errorText(errorCode))
            File(DIR, FILE).delete()
        }
    }

    /** Binds to update_engine (also picks up an update written before a launcher restart). */
    fun attach() {
        if (bound || blockedReason() != null) return
        bound = runCatching { engine?.bind(callback) == true }.getOrDefault(false)
    }

    suspend fun checkAndApply() {
        val s = _state.value
        if (s is OsState.Downloading || s is OsState.Applying || s is OsState.Checking) return
        blockedReason()?.let { _state.value = OsState.Failed(it); return }
        if (client.pairing() == null) { _state.value = OsState.Failed(t("common.not_paired")); return }
        attach()
        if (!bound) { _state.value = OsState.Failed(t("osupdater.update_service_unavailable")); return }
        _state.value = OsState.Checking
        runCatching {
            val info = client.signed("GET", "/v1/os?have=$version")
            if (!info.optBoolean("available")) { _state.value = OsState.UpToDate(version); return }
            val name = info.getString("version")
            // The server says «available», but a downgrade (an older, signed payload) is refused here too.
            if (!osNewer(name, version)) { _state.value = OsState.UpToDate(version); return }
            val sha = info.getString("sha256").lowercase()
            val size = info.getLong("size")
            val headers = info.getJSONArray("headers").let { a -> Array(a.length()) { a.getString(it) } }
            check(headers.any { it.startsWith("FILE_HASH=") }) { t("osupdater.incomplete_package") }
            target = name
            val free = File(DIR).usableSpace
            check(free > size + 512L * 1024 * 1024) { t("osupdater.not_enough_space") }
            val file = File(DIR, FILE)
            _state.value = OsState.Downloading(name, 0)
            var last = -1
            val got = client.download("/v1/os/payload", file) { n ->
                val pct = if (size > 0) (n * 100 / size).toInt().coerceIn(0, 100) else 0
                if (pct != last) { last = pct; _state.value = OsState.Downloading(name, pct) }
            }
            check(got == sha && file.length() == size) { file.delete(); t("common.file_is_corrupted") }
            file.setReadable(true, false) // update_engine reads it under its own uid
            _state.value = OsState.Applying(name, t("osupdater.verifying"), 0)
            engine!!.applyPayload("file://${file.path}", 0, size, headers)
        }.exceptionOrNull()?.let { _state.value = OsState.Failed(it.message ?: it.javaClass.simpleName) }
    }

    fun reboot() {
        context.getSystemService(PowerManager::class.java)?.reboot(null)
    }

    /** Why this build cannot update the system, or null. Checked without touching anything. */
    fun blockedReason(): String? {
        val domain = runCatching { File("/proc/self/attr/current").readText().trim('\u0000', ' ', '\n') }.getOrDefault("")
        return when {
            prop("ro.build.ab_update") != "true" -> t("osupdater.no_a_b")
            !domain.contains(":platform_app:") -> t("osupdater.needs_ember_0_1")
            !File(DIR).canWrite() -> t("osupdater.no_access_to_data")
            else -> null
        }
    }

    private fun errorText(code: Int) = when (code) {
        PAYLOAD_HASH_MISMATCH, PAYLOAD_SIZE_MISMATCH -> t("osupdater.package_is_corrupted")
        PAYLOAD_SIG_FAILED -> t("common.wrong_signature")
        PAYLOAD_TIMESTAMP -> t("osupdater.package_is_older_than")
        NOT_ENOUGH_SPACE -> t("osupdater.not_enough_space")
        DEVICE_CORRUPTED -> t("osupdater.write_error")
        USER_CANCELED -> t("common.cancelled")
        else -> t("osupdater.error", "code" to code)
    }

    companion object {
        const val DIR = "/data/ota_package"
        const val FILE = "ember.payload.bin"

        // android.os.UpdateEngine.UpdateStatusConstants / ErrorCodeConstants
        private const val DOWNLOADING = 3
        private const val VERIFYING = 4
        private const val FINALIZING = 5
        private const val UPDATED_NEED_REBOOT = 6
        private const val SUCCESS = 0
        private const val PAYLOAD_HASH_MISMATCH = 10
        private const val PAYLOAD_SIZE_MISMATCH = 11
        private const val PAYLOAD_SIG_FAILED = 12
        private const val USER_CANCELED = 48
        private const val NOT_ENOUGH_SPACE = 60
        private const val DEVICE_CORRUPTED = 61
        private const val UPDATED_BUT_NOT_ACTIVE = 52
        private const val PAYLOAD_TIMESTAMP = 51

        private fun prop(name: String): String? = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}
