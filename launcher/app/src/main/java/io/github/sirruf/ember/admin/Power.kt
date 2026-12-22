package io.github.sirruf.ember.admin

import io.github.sirruf.ember.ui.t

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.widget.Toast

/** Reboot / power off. Works only from the system image (REBOOT, SHUTDOWN are privileged); elsewhere says so. */
object Power {
    fun run(context: Context, shutdown: Boolean) {
        val ok = runCatching {
            if (shutdown) {
                context.startActivity(Intent("com.android.internal.intent.action.REQUEST_SHUTDOWN")
                    .putExtra("android.intent.extra.KEY_CONFIRM", false)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                context.getSystemService(PowerManager::class.java).reboot(null)
            }
        }.isSuccess
        if (!ok) Toast.makeText(context, t("common.needs_the_system_build"), Toast.LENGTH_SHORT).show()
    }
}
