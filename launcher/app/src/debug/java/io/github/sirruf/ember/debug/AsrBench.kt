package io.github.sirruf.ember.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.sirruf.ember.net.R1Client
import io.github.sirruf.ember.speech.Pcm
import io.github.sirruf.ember.speech.SherpaSpeechEngine
import io.github.sirruf.ember.speech.SpeechLang
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Debug builds only. Speed of on-device recognition on a WAV (16 kHz mono 16-bit) pushed to the app's files:
 *   adb push a.wav /sdcard/Android/data/io.github.sirruf.ember/files/a.wav
 *   adb shell am broadcast -n io.github.sirruf.ember/.debug.AsrBench --es file a.wav --es lang ru [--ei threads 4]
 *   adb logcat -s AsrBench
 * --ez server true also sends the WAV to the paired server (/v1/speech) and logs its text and round trip.
 * RTF = decode time / audio length; below 1 is faster than real time.
 */
class AsrBench : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            try {
                val name = intent.getStringExtra("file") ?: "a.wav"
                val lang = SpeechLang.of(intent.getStringExtra("lang"))
                val threads = intent.getIntExtra("threads", 4)
                val file = File(app.getExternalFilesDir(null), name)
                val (samples, rate) = Pcm.readWav(file.readBytes()) ?: error("not a 16-bit mono WAV: $file")
                require(rate == SherpaSpeechEngine.SAMPLE_RATE) { "need 16 kHz, got $rate" }
                val engine = SherpaSpeechEngine(app, { lang }, threads)
                val loadMs = engine.loadMs(lang)
                val (text, decodeMs) = runBlocking { engine.transcribe(samples, lang) }
                val audioMs = samples.size * 1000L / rate
                Log.i(TAG, "lang=${lang.code} threads=$threads audio=${audioMs}ms load=${loadMs}ms decode=${decodeMs}ms rtf=${"%.3f".format(decodeMs.toDouble() / audioMs)} text=$text")
                if (intent.getBooleanExtra("server", false)) {
                    val pcm = ByteArray(samples.size * 2).also { b ->
                        samples.forEachIndexed { i, f -> val v = (f * 32768f).toInt().coerceIn(-32768, 32767); b[2 * i] = v.toByte(); b[2 * i + 1] = (v shr 8).toByte() }
                    }
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    val serverText = runCatching { runBlocking { R1Client(app).speech(pcm) } }.getOrElse { "error: $it" }
                    Log.i(TAG, "server round=${android.os.SystemClock.elapsedRealtime() - t0}ms text=$serverText")
                }
            } catch (e: Throwable) {
                Log.e(TAG, "failed: $e")
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object { const val TAG = "AsrBench" }
}
