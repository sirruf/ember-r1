package io.github.sirruf.ember.speech

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** Streaming zipformer transducers, in assets/asr: ru — alphacep small int8 (Apache-2.0), en — Kroko (CC-BY-SA 4.0); es — [SpeechPack]. */
enum class SpeechLang(val code: String, val title: String, val dir: String, val encoder: String, val decoder: String, val joiner: String) {
    Ru("ru", "Русский", "asr/ru-small", "encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx"),
    En("en", "English", "asr/en-small", "encoder.onnx", "decoder.onnx", "joiner.onnx"),
    Es("es", "Español", "", "encoder.onnx", "decoder.onnx", "joiner.onnx");

    /** Its model is on the R1 (Spanish is downloaded). */
    val here: Boolean get() = this != Es || SpeechPack.ready
    fun file(name: String): String = if (this == Es) SpeechPack.path(name) else "$dir/$name"

    fun next(): SpeechLang = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(code: String?): SpeechLang = entries.firstOrNull { it.code == code } ?: Ru
    }
}

/**
 * On-device speech to text with sherpa-onnx: audio from the mic goes straight into a streaming
 * recognizer, partial text appears while the button is held, nothing leaves the device.
 * Push-to-talk, so no endpoint detection: release = end of the phrase.
 */
class SherpaSpeechEngine(
    private val context: Context,
    private val lang: () -> SpeechLang,
    private val threads: Int = 4,
) : SpeechEngine {
    // One thread owns the native recognizers: loading and decoding never run at the same time.
    private val asr = Executors.newSingleThreadExecutor { Thread(it, "asr").apply { priority = Thread.MAX_PRIORITY } }.asCoroutineDispatcher()
    private val recognizers = mutableMapOf<SpeechLang, OnlineRecognizer>()
    @Volatile private var stopRequested = false
    @Volatile private var cancelRequested = false

    /**
     * Load the current language in the background and run it once on half a second of silence: the first decode
     * after loading is slow (ONNX sets up its buffers then), so the first press would pay for it otherwise.
     */
    fun preload(scope: CoroutineScope = CoroutineScope(SupervisorJob())) {
        scope.launch(asr) {
            val l = lang()
            if (!l.here) return@launch
            val t0 = SystemClock.elapsedRealtime()
            runCatching { warm(recognizer(l)) }.onSuccess { android.util.Log.i("EmberAsr", "${l.code} ready in ${SystemClock.elapsedRealtime() - t0} ms") }
                .onFailure { android.util.Log.w("EmberAsr", "${l.code} did not load", it) }
        }
    }

    private val warmed = mutableSetOf<OnlineRecognizer>()
    private fun warm(rec: OnlineRecognizer) {
        if (!warmed.add(rec)) return
        val stream = rec.createStream()
        try {
            stream.acceptWaveform(FloatArray(SAMPLE_RATE / 2), SAMPLE_RATE)
            stream.inputFinished()
            while (rec.isReady(stream)) rec.decode(stream)
        } finally { stream.release() }
    }

    private fun recognizer(l: SpeechLang): OnlineRecognizer = recognizers.getOrPut(l) {
        val config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(l.file(l.encoder), l.file(l.decoder), l.file(l.joiner)),
                tokens = l.file("tokens.txt"),
                numThreads = threads,
                provider = "cpu",
            ),
            endpointConfig = EndpointConfig(),
            enableEndpoint = false,
            decodingMethod = "greedy_search",
        )
        check(l.here) { "speech pack" }
        OnlineRecognizer(if (l == SpeechLang.Es) null else context.assets, config)
    }

    /**
     * The pre-roll: the side button went down, the mic opens at once and keeps the last [PREROLL_MS] in memory. The
     * detector knows it is a hold only after 400 ms; then [listen] takes this mic with what it heard, so the first
     * word is not cut. A press, not a hold: [disarm] on the release drops it all (nothing is kept or sent).
     */
    private inner class PreRoll(val mic: AudioRecord) {
        private val ring = ArrayDeque<ShortArray>()
        @Volatile var sink: kotlinx.coroutines.channels.Channel<ShortArray>? = null
        @Volatile var stop = false
        val thread = Thread({
            try {
                mic.startRecording()
                val keep = PREROLL_MS * SAMPLE_RATE / 1000 / CHUNK + 1
                val maxChunks = SAMPLE_RATE * MAX_KEEP_S / CHUNK * 4
                var sent = 0
                val since = SystemClock.uptimeMillis()
                while (!stop) {
                    // Nobody took it and no release came (the window lost the key): the mic does not stay open.
                    if (sink == null && SystemClock.uptimeMillis() - since > PREROLL_ORPHAN_MS) { if (pre === this@PreRoll) pre = null; break }
                    val pcm = ShortArray(CHUNK)
                    val n = mic.read(pcm, 0, pcm.size)
                    if (n <= 0) continue
                    val chunk = if (n == CHUNK) pcm else pcm.copyOf(n)
                    synchronized(this) {
                        val s = sink
                        if (s != null) { if (sent++ < maxChunks) s.trySend(chunk) }
                        else { ring.addLast(chunk); while (ring.size > keep) ring.removeFirst() }
                    }
                }
                runCatching { mic.stop() }
            } finally {
                runCatching { mic.release() }
                synchronized(this) { sink?.close(); ring.clear() }
            }
        }, "preroll")

        /** [listen] takes over: what was heard goes first, the rest follows. */
        fun adopt(to: kotlinx.coroutines.channels.Channel<ShortArray>) = synchronized(this) {
            ring.forEach { to.trySend(it) }
            ring.clear()
            sink = to
        }
    }

    @Volatile private var pre: PreRoll? = null

    /** The side button is down: start hearing now, in case it is a hold. */
    @SuppressLint("MissingPermission")
    fun preArm() {
        if (pre != null) return
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, CHUNK * 2 * 4))
        }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED } ?: return
        pre = PreRoll(mic).also { it.thread.start() }
    }

    /** The button is up and nobody took the pre-roll (a press, not a hold): drop it. */
    fun disarm() { pre?.let { pre = null; it.stop = true } }

    /** A hold starts: called at once (before [listen] runs in its coroutine), so an early release is not lost. */
    fun begin() { session++; stopRequested = false; cancelRequested = false }
    /** Which hold the flags belong to: an older flow closing late must not cancel the new one, and its mic loop ends. */
    @Volatile private var session = 0

    @SuppressLint("MissingPermission")
    override fun listen(): Flow<SpeechUpdate> = callbackFlow {
        watching = false // the push-to-talk takes the mic from the stop-word listener
        // The flags are reset by [begin], at the hold itself: a release that comes before this flow starts must still stop it.
        val my = session
        val done = { stopRequested || cancelRequested || session != my }
        val l = lang()
        // The mic starts at once on its own thread; the model may still be loading (first press after a start,
        // another language): what is said meanwhile waits in [chunks] and is decoded when the model is ready.
        val chunks = kotlinx.coroutines.channels.Channel<ShortArray>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        // The pre-roll heard the start of the phrase: take its mic instead of opening another one.
        val taken = pre?.also { pre = null; it.adopt(chunks) }
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = if (taken != null) taken.mic else runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, CHUNK * 2 * 4))
        }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        if (mic == null) { trySend(SpeechUpdate.Failed("mic")); close(); return@callbackFlow }
        val recording = if (taken != null) launch(kotlinx.coroutines.Dispatchers.IO) {
            try { while (!done()) kotlinx.coroutines.delay(20) } finally { taken.stop = true }
        } else launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                mic.startRecording()
                val maxChunks = SAMPLE_RATE * MAX_KEEP_S / CHUNK
                var count = 0
                while (!done()) {
                    val pcm = ShortArray(CHUNK)
                    val n = mic.read(pcm, 0, pcm.size)
                    if (n <= 0) continue
                    if (count++ < maxChunks * 4) chunks.trySend(if (n == CHUNK) pcm else pcm.copyOf(n))
                }
                mic.stop()
            } finally {
                runCatching { mic.release() }
                chunks.close()
            }
        }
        val job = launch(asr) {
            val rec = runCatching { recognizer(l) }.getOrElse {
                cancelRequested = true; trySend(SpeechUpdate.Failed("model: ${it.javaClass.simpleName}")); close(); return@launch
            }
            val stream = rec.createStream("")
            val kept = java.io.ByteArrayOutputStream(SAMPLE_RATE * 2 * 8)
            val maxKept = SAMPLE_RATE * 2 * MAX_KEEP_S
            var shown = ""
            try {
                for (pcm in chunks) {
                    if (cancelRequested) break
                    val n = pcm.size
                    if (kept.size() < maxKept) for (i in 0 until n) { val v = pcm[i].toInt(); kept.write(v and 0xff); kept.write((v shr 8) and 0xff) }
                    stream.acceptWaveform(Pcm.toFloat(pcm, n), SAMPLE_RATE)
                    while (rec.isReady(stream)) rec.decode(stream)
                    val text = SpeechText.pretty(rec.getResult(stream).text, l)
                    if (text != shown) { shown = text; trySend(SpeechUpdate.Partial(text)) }
                }
                if (!cancelRequested) {
                    // A little silence pushes the last word out of the model's lookahead.
                    stream.acceptWaveform(FloatArray(SAMPLE_RATE * TAIL_MS / 1000), SAMPLE_RATE)
                    stream.inputFinished()
                    while (rec.isReady(stream)) rec.decode(stream)
                    trySend(SpeechUpdate.Final(SpeechText.pretty(rec.getResult(stream).text, l), kept.toByteArray()))
                }
            } finally {
                stream.release()
                close()
            }
        }
        awaitClose { if (!job.isCompleted && session == my) cancelRequested = true; recording.cancel() }
    }

    @Volatile private var watching = false

    /**
     * While the R1 speaks: listen for a stop word («стоп», «хватит»…). Echo cancelling is asked for, and words that
     * are in the spoken text itself are ignored, so the R1 does not stop itself. Ends with [stopWatching] or a hit.
     */
    @SuppressLint("MissingPermission")
    fun watchStopWords(spoken: String, onHit: () -> Unit) {
        watching = true
        val l = lang()
        val said = spoken.lowercase()
        val words = STOP_WORDS.filter { it !in said }
        CoroutineScope(SupervisorJob() + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.w("EmberAsr", "stop-word listener failed", e) }).launch(asr) {
            if (!watching) return@launch
            val rec = runCatching { recognizer(l) }.getOrNull() ?: return@launch
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val mic = runCatching {
                AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, CHUNK * 2 * 4))
            }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED } ?: return@launch
            val aec = if (android.media.audiofx.AcousticEchoCanceler.isAvailable())
                runCatching { android.media.audiofx.AcousticEchoCanceler.create(mic.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
            val stream = rec.createStream("")
            val pcm = ShortArray(CHUNK)
            try {
                mic.startRecording()
                while (watching) {
                    val n = mic.read(pcm, 0, pcm.size)
                    if (n <= 0) continue
                    stream.acceptWaveform(Pcm.toFloat(pcm, n), SAMPLE_RATE)
                    while (rec.isReady(stream)) rec.decode(stream)
                    val heard = rec.getResult(stream).text.lowercase()
                    if (words.any { w -> heard.split(Regex("[^\\p{L}]+")).any { it.startsWith(w) } }) {
                        watching = false
                        onHit()
                    }
                }
            } finally {
                runCatching { mic.stop() }
                runCatching { aec?.release() }
                runCatching { mic.release() }
                stream.release()
            }
        }
    }

    fun stopWatching() { watching = false }

    override fun stop() { stopRequested = true }
    override fun cancel() { cancelRequested = true }

    /** Whole utterance at once (bench and tests): text and how long decoding took. */
    suspend fun transcribe(samples: FloatArray, l: SpeechLang): Pair<String, Long> = withContext(asr) {
        val rec = recognizer(l)
        val t0 = SystemClock.elapsedRealtime()
        val stream = rec.createStream("")
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            stream.acceptWaveform(FloatArray(SAMPLE_RATE * TAIL_MS / 1000), SAMPLE_RATE)
            stream.inputFinished()
            while (rec.isReady(stream)) rec.decode(stream)
            SpeechText.pretty(rec.getResult(stream).text, l) to (SystemClock.elapsedRealtime() - t0)
        } finally { stream.release() }
    }

    fun loadMs(l: SpeechLang): Long = SystemClock.elapsedRealtime().let { t -> recognizer(l); SystemClock.elapsedRealtime() - t }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val CHUNK = SAMPLE_RATE / 10 // 100 ms
        /** How much the pre-roll keeps from before the hold was known (the detector needs 400 ms). */
        const val PREROLL_MS = 600
        /** A pre-roll nobody took closes the mic after this long. */
        const val PREROLL_ORPHAN_MS = 3000L
        /** Words that cut the R1 off while it speaks (prefixes: «хватит», «стоп», «замолчи»…). */
        val STOP_WORDS = listOf("стоп", "хватит", "замолч", "тише", "подожд", "stop", "enough", "quiet", "wait",
            "basta", "calla", "cálla", "silencio", "espera", "detente")
        const val MAX_KEEP_S = 30 // the server takes up to 30 s
        const val TAIL_MS = 2000 // Kroko holds the last words until ~2 s of silence
    }
}

/** 16-bit PCM helpers, pure for tests. */
object Pcm {
    fun toFloat(pcm: ShortArray, n: Int = pcm.size): FloatArray = FloatArray(n) { pcm[it] / 32768f }

    /** Mono 16-bit PCM WAV → samples; null for anything else. Sample rate is returned for the caller to check. */
    fun readWav(bytes: ByteArray): Pair<FloatArray, Int>? {
        fun u16(o: Int) = (bytes[o].toInt() and 0xff) or ((bytes[o + 1].toInt() and 0xff) shl 8)
        fun u32(o: Int) = u16(o) or (u16(o + 2) shl 16)
        if (bytes.size < 44 || String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WAVE") return null
        var o = 12
        var rate = 0; var channels = 0; var bits = 0
        while (o + 8 <= bytes.size) {
            val id = String(bytes, o, 4); val size = u32(o + 4)
            if (id == "fmt ") { channels = u16(o + 10); rate = u32(o + 12); bits = u16(o + 22) }
            if (id == "data") {
                if (channels != 1 || bits != 16) return null
                val end = minOf(bytes.size, o + 8 + size)
                val n = (end - o - 8) / 2
                return FloatArray(n) { (u16(o + 8 + it * 2).toShort()) / 32768f } to rate
            }
            o += 8 + size + (size and 1)
        }
        return null
    }
}

/** Model output → text for a person: the models give "да переносим" / "YES WE MOVE IT". */
object SpeechText {
    fun pretty(raw: String, lang: SpeechLang): String {
        var t = raw.trim().replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return t
        if (lang == SpeechLang.En && t.none { it.isLowerCase() }) {
            t = t.lowercase().replace(Regex("\\bi\\b"), "I").replace(Regex("\\bi'(m|ll|ve|d)\\b")) { "I'" + it.groupValues[1] }
        }
        return t.replaceFirstChar { it.uppercaseChar() }
    }
}
