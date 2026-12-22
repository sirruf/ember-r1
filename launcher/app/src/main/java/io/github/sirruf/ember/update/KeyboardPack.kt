package io.github.sirruf.ember.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Russian layout for the R1's keyboard (AnySoftKeyboard finds it by itself and has it on by default: the R1 has no
 * keyboard settings). It rides inside the launcher (assets/keyboard-ru.apk, module :keyboard-ru) and is installed
 * here, silently (INSTALL_PACKAGES), when missing or older than the bundled one.
 */
object KeyboardPack {
    const val PACKAGE = "io.github.sirruf.ember.keyboard.ru"
    private const val ASSET = "keyboard-ru.apk"
    private const val TAG = "EmberKbd"

    suspend fun ensure(c: Context) = withContext(Dispatchers.IO) {
        runCatching {
            val pm = c.packageManager
            if (pm.checkPermission(android.Manifest.permission.INSTALL_PACKAGES, c.packageName) != PackageManager.PERMISSION_GRANTED) return@runCatching
            val file = java.io.File(c.cacheDir, ASSET)
            c.assets.open(ASSET).use { i -> file.outputStream().use { i.copyTo(it) } }
            val bundled = pm.getPackageArchiveInfo(file.path, 0)?.longVersionCode ?: return@runCatching
            val installed = runCatching { pm.getPackageInfo(PACKAGE, 0).longVersionCode }.getOrNull()
            if (installed != null && installed >= bundled) { file.delete(); return@runCatching }
            val installer = pm.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(PACKAGE)
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { s ->
                file.inputStream().use { input -> s.openWrite("base.apk", 0, file.length()).use { out -> input.copyTo(out); s.fsync(out) } }
                val pi = PendingIntent.getBroadcast(c, id, Intent(c, KeyboardPackReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                s.commit(pi.intentSender)
            }
            file.delete()
            Log.i(TAG, "installing keyboard pack $bundled (had $installed)")
        }.onFailure { Log.w(TAG, "keyboard pack not installed", it) }
    }
}

/** Result of the keyboard pack install: only logged. */
class KeyboardPackReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        Log.i("EmberKbd", "keyboard pack install status $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""}")
    }
}
