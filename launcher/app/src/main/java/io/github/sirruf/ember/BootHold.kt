package io.github.sirruf.ember

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.UserManager

/**
 * The home screen while the R1 boots, before Android unlocks the user's storage. The launcher itself (MainActivity)
 * keeps its data in credential-encrypted storage, so it cannot start that early; without this Android shows its own
 * stand-in (Settings' FallbackHome: «Запуск устройства…» over the wallpaper, with the system status bar).
 *
 * Direct-boot aware, touches no storage: a black full-screen window (the launcher's PowerOn grows out of black),
 * then MainActivity as soon as the user is unlocked. Its HOME filter has a lower priority than MainActivity's,
 * so once storage is unlocked Android resolves HOME to the launcher, never here.
 */
class BootHold : Activity() {
    private var waiting: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (getSystemService(UserManager::class.java).isUserUnlocked) { go(); return }
        waiting = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = go()
        }.also { registerReceiver(it, IntentFilter(Intent.ACTION_USER_UNLOCKED)) }
    }

    private fun go() {
        if (isFinishing) return
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        overridePendingTransition(0, 0)
        finish()
    }

    override fun onDestroy() {
        waiting?.let { unregisterReceiver(it) }
        super.onDestroy()
    }
}
