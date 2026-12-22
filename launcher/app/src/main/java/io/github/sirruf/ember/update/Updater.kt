package io.github.sirruf.ember.update

import io.github.sirruf.ember.ui.t

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import io.github.sirruf.ember.net.R1Client
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val at: Long) : UpdateState
    /** [shown]: full-screen progress. A manual check shows it from the start; the daily one only when installing. */
    data class Downloading(val version: String, val percent: Int, val shown: Boolean = false) : UpdateState
    data class Installing(val version: String) : UpdateState
    data class Failed(val reason: String) : UpdateState
}

/**
 * Launcher over the air from the paired server. Installs only when all three hold:
 *  1. SHA-256 of the download = the hash in the encrypted, signed /v1/update reply;
 *  2. the APK is signed by the same certificate as this launcher;
 *  3. its versionCode is higher than ours.
 * As device owner the install is silent; otherwise Android asks the person.
 */
class Updater(private val context: Context, private val client: R1Client) {
    init { current = this }

    companion object {
        /** The live updater, for [UpdateStatusReceiver]. */
        @Volatile internal var current: Updater? = null
    }

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val pm = context.packageManager
    private fun self(): PackageInfo = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    val versionName: String get() = self().versionName ?: "?"

    private val prefs = context.getSharedPreferences("r1-update", Context.MODE_PRIVATE)

    /** Version we just updated to, once, right after the restart (for «Обновлено до …»). */
    fun takeJustUpdated(): String? {
        val pending = prefs.getString("pending", null) ?: return null
        prefs.edit().remove("pending").apply()
        return pending.takeIf { it == versionName }
    }

    /** The install did not happen (cancelled, refused, failed): close the update screen and say why. */
    internal fun installFailed(status: Int, message: String?) {
        prefs.edit().remove("pending").apply()
        _state.value = UpdateState.Failed(when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> t("common.cancelled")
            PackageInstaller.STATUS_FAILURE_BLOCKED -> t("updater.blocked")
            PackageInstaller.STATUS_FAILURE_STORAGE -> t("updater.no_space")
            else -> message?.take(40) ?: t("updater.not_installed")
        })
    }

    /** Only asks: the newer version's name, or null when this one is the newest. Installs nothing. */
    suspend fun available(): String? {
        val os = listOf("ro.ember.version", "ro.EMBER.version").firstNotNullOfOrNull { k ->
            runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, k) as String }.getOrNull()?.takeIf { it.isNotEmpty() }
        } ?: ""
        val info = client.signed("GET", "/v1/update?have=${self().longVersionCode}&os=${java.net.URLEncoder.encode(os, "UTF-8")}")
        return if (info.optBoolean("available") && info.optLong("version_code") > self().longVersionCode) info.optString("version_name") else null
    }

    suspend fun checkAndInstall(manual: Boolean = false) {
        if (_state.value is UpdateState.Downloading || _state.value is UpdateState.Installing) return
        if (client.pairing() == null) { _state.value = UpdateState.Failed(t("common.not_paired")); return }
        _state.value = UpdateState.Checking
        val me = self()
        val result = runCatching {
            // os: the server holds back releases that need a newer EMBER (privileged permissions it allowlists).
            // Images up to 0.1.7 have only ro.EMBER.version.
            val os = listOf("ro.ember.version", "ro.EMBER.version").firstNotNullOfOrNull { k ->
                runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, k) as String }.getOrNull()?.takeIf { it.isNotEmpty() }
            } ?: ""
            val info = client.signed("GET", "/v1/update?have=${me.longVersionCode}&os=${java.net.URLEncoder.encode(os, "UTF-8")}")
            if (!info.optBoolean("available")) { _state.value = UpdateState.UpToDate(System.currentTimeMillis()); return }
            val name = info.getString("version_name")
            val code = info.getLong("version_code")
            val sha = info.getString("sha256").lowercase()
            val size = info.getLong("size")
            if (code <= me.longVersionCode) { _state.value = UpdateState.UpToDate(System.currentTimeMillis()); return }

            val file = File(context.cacheDir, "update.apk")
            _state.value = UpdateState.Downloading(name, 0, manual)
            var last = -1
            val got = client.download("/v1/update/apk", file) { n ->
                val pct = if (size > 0) (n * 100 / size).toInt().coerceIn(0, 100) else 0
                if (pct != last) { last = pct; _state.value = UpdateState.Downloading(name, pct, manual) }
            }
            check(got == sha) { t("common.file_is_corrupted") }
            verifyApk(file, code)
            _state.value = UpdateState.Installing(name)
            prefs.edit().putString("pending", name).commit()
            install(file)
        }
        result.exceptionOrNull()?.let { _state.value = UpdateState.Failed(it.message ?: it.javaClass.simpleName) }
    }

    private fun verifyApk(file: File, code: Long) {
        val info = pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: error(t("updater.not_an_apk"))
        check(info.packageName == context.packageName) { t("updater.wrong_package") }
        check(info.longVersionCode == code && code > self().longVersionCode) { t("updater.not_a_newer_version") }
        // SHA-256 of each signing certificate: a 32-bit array hash would be easy to collide.
        fun digests(signers: Array<android.content.pm.Signature>?) =
            signers?.map { io.github.sirruf.ember.net.R1Protocol.sha256Hex(it.toByteArray()) }?.toSet().orEmpty()
        val mine = digests(self().signingInfo?.apkContentsSigners)
        val theirs = digests(info.signingInfo?.apkContentsSigners)
        check(mine.isNotEmpty() && mine == theirs) { t("common.wrong_signature") }
    }

    private suspend fun install(file: File) = withContext(Dispatchers.IO) {
        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            file.inputStream().use { input -> s.openWrite("base.apk", 0, file.length()).use { out -> input.copyTo(out); s.fsync(out) } }
            val intent = Intent(context, UpdateStatusReceiver::class.java)
            val pi = PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            s.commit(pi.intentSender)
        }
        // On success Android replaces and restarts us; HOME comes back with the new version.
    }
}

/** Result of the install session. Pending user action only happens without device owner. */
class UpdateStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                (intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let {
                    context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            PackageInstaller.STATUS_SUCCESS -> context.startActivity(
                Intent(context, io.github.sirruf.ember.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
            else -> {
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                android.util.Log.w("Updater", "install failed: $status $msg")
                Updater.current?.installFailed(status, msg)
            }
        }
    }
}
