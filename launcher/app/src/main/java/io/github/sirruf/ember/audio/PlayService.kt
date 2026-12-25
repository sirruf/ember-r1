package io.github.sirruf.ember.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log

/**
 * Keeps the launcher a foreground app while the radio or a podcast plays. Without it Android 16 cuts the launcher's
 * network about 5 s after the screen goes dark (and marks its sound as background playback): the stream ran out of its
 * buffer some 25 s later and every reconnect failed with «no network» until the screen came back. Nothing else is done
 * here: the players and the media session stay where they are. EMBER shows no notifications, the one Android requires
 * stays out of sight.
 */
class PlayService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, io.github.sirruf.ember.ui.t("player.radio"), NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(intent?.getStringExtra("title") ?: "").setOngoing(true).build()
        runCatching { startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) }
            .onFailure { Log.w(TAG, "startForeground: $it"); stopSelf() }
        return START_NOT_STICKY
    }

    companion object {
        private const val TAG = "PlayService"
        private const val CHANNEL = "playback"
        private const val ID = 1702
        private const val STOP = "stop"
        private var on = false

        /** Started while something plays, stopped when it is paused or gone; a repeat of the same wish does nothing. */
        fun want(c: Context, playing: Boolean, title: String) {
            if (playing == on) return
            on = playing
            val i = Intent(c, PlayService::class.java)
            runCatching {
                if (playing) c.startForegroundService(i.putExtra("title", title))
                else c.startService(i.setAction(STOP))
            }.onFailure { Log.w(TAG, "want($playing): $it"); on = false }
        }
    }
}
