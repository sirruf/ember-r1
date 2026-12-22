package io.github.sirruf.ember.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import kotlin.math.sqrt

/** Holds the mic (and a partial wake lock) while the dictaphone records; nothing else. */
class RecorderService : Service() {
    @Volatile private var stopping = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stopping = true; return START_NOT_STICKY }
        if (worker != null) return START_NOT_STICKY
        val id = intent?.getLongExtra("id", 0L)?.takeIf { it > 0 } ?: System.currentTimeMillis()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, io.github.sirruf.ember.ui.t("recorder.recorder"), NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(io.github.sirruf.ember.ui.t("recorder.recording_3")).setOngoing(true).build()
        startForeground(1701, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        stopping = false
        worker = Thread({ record(id) }, "dictaphone").apply { start() }
        return START_NOT_STICKY
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun record(id: Long) {
        val wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "r1:dictaphone")
        wake.acquire(Recorder.MAX_MS + 60_000)
        val rate = Recorder.RATE
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = runCatching {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate))
        }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        var samples = 0L
        try {
            if (mic == null) return
            BufferedOutputStream(FileOutputStream(Recorder.pcm(this, id)), 64 * 1024).use { out ->
                val buf = ShortArray(rate / 10) // 100 ms
                val bytes = ByteArray(buf.size * 2)
                mic.startRecording()
                while (!stopping && samples * 1000 / rate < Recorder.MAX_MS) {
                    val n = mic.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n) {
                        val v = buf[i].toInt()
                        bytes[2 * i] = (v and 0xff).toByte(); bytes[2 * i + 1] = (v shr 8).toByte()
                        sum += v.toDouble() * v
                    }
                    out.write(bytes, 0, n * 2)
                    samples += n
                    val rms = sqrt(sum / n) / 32768.0
                    Recorder.progress(id, samples * 1000 / rate, (rms * 6).coerceIn(0.0, 1.0).toFloat())
                }
            }
        } finally {
            runCatching { mic?.stop() }; mic?.release()
            if (wake.isHeld) wake.release()
            worker = null
            Recorder.ended(id)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    companion object {
        const val STOP = "stop"
        private const val CHANNEL = "dictaphone"
    }
}
