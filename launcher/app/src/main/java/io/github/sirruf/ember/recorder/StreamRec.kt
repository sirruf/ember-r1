package io.github.sirruf.ember.recorder

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A recording of what plays: [key] is the station or episode, [label] what the recorder list shows, [ms] recorded so far. */
data class StreamLive(val id: Long, val key: String, val label: String, val ms: Long, val limitMs: Long, val stopRadio: Boolean = false)

/**
 * Records the radio or a podcast from the player itself (not the mic): the decoded sound is tapped before the speaker,
 * folded to mono and brought to 16 kHz, into the recorder's PCM file. When it stops, the recorder transcribes and sums
 * it up as any recording. It ends at its limit, on stop, and when another station or episode starts.
 */
@OptIn(UnstableApi::class)
object StreamRec {
    const val MAX_MIN = 120
    private val _live = MutableStateFlow<StreamLive?>(null)
    val live: StateFlow<StreamLive?> = _live.asStateFlow()
    /** Called on the main thread with the id of a finished recording (the view model files and transcribes it). */
    @Volatile var finished: ((Long, String) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    private val lock = Any()
    private var out: BufferedOutputStream? = null
    private var down = Downsampler(44_100, 2)
    private var samples = 0L
    private var lastPublish = 0L

    /** For the players' builders: their sound passes through [sink] on its way to the speaker. */
    fun renderers(c: Context): DefaultRenderersFactory = object : DefaultRenderersFactory(c) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(TeeAudioProcessor(sink))).build()
    }

    private val sink = object : TeeAudioProcessor.AudioBufferSink {
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) = synchronized(lock) {
            down = if (encoding == C.ENCODING_PCM_16BIT) Downsampler(sampleRateHz, channelCount) else Downsampler(0, 0)
        }
        override fun handleBuffer(buffer: ByteBuffer) {
            synchronized(lock) {
                val o = out ?: return
                val got = down.feed(buffer.order(ByteOrder.LITTLE_ENDIAN)) ?: return
                o.write(got)
                samples += got.size / 2
            }
            val now = System.currentTimeMillis()
            if (now - lastPublish < 1000) return
            lastPublish = now
            val ms = samples * 1000 / Recorder.RATE
            main.post {
                val l = _live.value ?: return@post
                _live.value = l.copy(ms = ms)
                if (ms >= l.limitMs) stop()
            }
        }
    }

    private var app: Context? = null

    /** [stopRadio]: the radio was started for this recording (RecPlans) and goes off with it. */
    fun start(c: Context, key: String, label: String, minutes: Int, stopRadio: Boolean = false): Boolean {
        if (_live.value != null) return false
        app = c.applicationContext
        val id = System.currentTimeMillis()
        synchronized(lock) {
            out = BufferedOutputStream(FileOutputStream(Recorder.pcm(c, id)), 64 * 1024)
            samples = 0
        }
        _live.value = StreamLive(id, key, label, 0, minutes.coerceIn(1, MAX_MIN + 1) * 60_000L, stopRadio)
        return true
    }

    fun stop() {
        val l = _live.value ?: return
        synchronized(lock) { runCatching { out?.close() }; out = null }
        _live.value = null
        if (l.stopRadio) io.github.sirruf.ember.radio.RadioPlayer.stop()
        // No view model (the launcher was not on screen since a restart): filed here, transcribed when the recorder opens.
        finished?.invoke(l.id, l.label) ?: app?.let { Recordings.added(it, l.id, l.label) }
    }

    /** A player starts [key] (null: the radio stopped): a recording of something else ends here. */
    fun switched(key: String?) { _live.value?.let { if (it.key != key) stop() } }

    /** Stereo (or more) 16-bit at any rate → mono 16-bit at 16 kHz, averaging each output sample's span (a plain low-pass). */
    class Downsampler(private val rate: Int, private val channels: Int) {
        private var acc = 0L
        private var n = 0
        private var phase = 0L

        fun feed(b: ByteBuffer): ByteArray? {
            if (rate <= 0 || channels <= 0) return null
            val frames = b.remaining() / (2 * channels)
            val res = ByteBuffer.allocate((frames.toLong() * Recorder.RATE / rate + 2).toInt() * 2).order(ByteOrder.LITTLE_ENDIAN)
            var p = b.position()
            repeat(frames) {
                var sum = 0
                repeat(channels) { sum += b.getShort(p).toInt(); p += 2 }
                acc += sum / channels; n++
                phase += Recorder.RATE
                if (phase >= rate) {
                    phase -= rate
                    res.putShort((acc / n).toInt().toShort()); acc = 0; n = 0
                }
            }
            return res.array().copyOf(res.position())
        }
    }
}
