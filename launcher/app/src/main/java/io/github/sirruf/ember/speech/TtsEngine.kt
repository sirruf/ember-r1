package io.github.sirruf.ember.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors

/**
 * Speaks the assistant's answers on the R1 itself: Piper voices (ru: irina, en: amy, es: claude from [SpeechPack]) through sherpa-onnx.
 * Sentence by sentence: the next one is synthesised while the current one plays, so speech starts fast.
 * [stop] cuts it off at once (tap, button, wheel, hold, or a stop word heard by [onStarted]'s listener).
 */
class TtsEngine(private val context: Context, private val spanish: () -> Boolean = { false }) {
    private val synth = Executors.newSingleThreadExecutor { Thread(it, "tts").apply { priority = Thread.MAX_PRIORITY - 1 } }.asCoroutineDispatcher()
    private val playback = Executors.newSingleThreadExecutor { Thread(it, "tts-play") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.w("EmberTts", "speech failed", e); _speaking.value = false })
    private val voices = mutableMapOf<String, OfflineTts>()
    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()
    private var job: Job? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var generation = 0

    /** Called when speech starts and stops (the radio ducks, the stop-word listener runs). */
    var onStarted: (String) -> Unit = {}
    var onStopped: () -> Unit = {}

    /** espeak-ng needs real files: copied out of the APK once per launcher version. */
    private fun dataDir(): String {
        val dir = File(context.filesDir, "espeak-ng-data")
        val mark = File(dir, ".version")
        val v = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toString()
        if (mark.takeIf { it.exists() }?.readText() != v) {
            dir.deleteRecursively()
            copyAssets("tts/espeak-ng-data", dir)
            mark.writeText(v)
        }
        return dir.absolutePath
    }

    private fun copyAssets(from: String, to: File) {
        val list = context.assets.list(from).orEmpty()
        if (list.isEmpty()) {
            to.parentFile?.mkdirs()
            context.assets.open(from).use { i -> to.outputStream().use { i.copyTo(it) } }
        } else {
            to.mkdirs()
            list.forEach { copyAssets("$from/$it", File(to, it)) }
        }
    }

    /** es from [SpeechPack]; en and ru from the APK's assets, or from [VoicePack] in builds without them. */
    private fun voice(lang: String): OfflineTts = voices.getOrPut(lang) {
        val es = lang == "es"
        val assets = !es && VoicePack.bundled
        check(es || assets || VoicePack.has(lang)) { "no $lang voice yet" }
        OfflineTts(if (assets) context.assets else null, OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = when { es -> SpeechPack.path("voice.onnx"); assets -> "tts/$lang/model.onnx"; else -> VoicePack.path(lang, "model.onnx") },
                    tokens = when { es -> SpeechPack.path("voice-tokens.txt"); assets -> "tts/$lang/tokens.txt"; else -> VoicePack.path(lang, "tokens.txt") },
                    dataDir = dataDir()),
                numThreads = 4, provider = "cpu",
            ),
        ))
    }

    /** Whole text to samples (self-check in the emulator). */
    fun synthesize(text: String): Pair<FloatArray, Int>? = runCatching {
        voice(voiceOf(text, latin(text))).generate(clean(text), 0, 1.0f).let { it.samples to it.sampleRate }
    }.getOrNull()

    private fun latin(text: String) = if (SpeechPack.ready && isSpanish(text, spanish())) "es" else "en"

    /** Load the voice ahead, so the first answer is not late. */
    fun preload() { scope.launch(synth) { runCatching { voice(if (spanish() && SpeechPack.ready) "es" else "ru") } } }

    fun speak(text: String) {
        stop()
        val parts = sentences(clean(text))
        if (parts.isEmpty()) return
        val latin = latin(text)
        val gen = ++generation
        _speaking.value = true
        onStarted(text)
        val ready = Channel<Pair<FloatArray, Int>>(capacity = 2)
        job = scope.launch {
            val producer = launch(synth) {
                for (p in parts) {
                    if (!isActive || gen != generation) break
                    val audio = runCatching { voice(voiceOf(p, latin)).generate(p, 0, 1.05f) }.getOrNull() ?: continue
                    ready.send(audio.samples to audio.sampleRate)
                }
                ready.close()
            }
            launch(playback) {
                for ((samples, rate) in ready) {
                    if (gen != generation) break
                    // Never let playback take the launcher down: a broken audio path only means silence.
                    if (runCatching { play(samples, rate, gen) }.isFailure) break
                }
                producer.cancel()
                if (gen == generation) finish()
            }
        }
    }

    private fun play(samples: FloatArray, rate: Int, gen: Int) {
        val t = track?.takeIf { it.sampleRate == rate } ?: run {
            track?.release()
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                // 16-bit PCM: the R1's audio HAL has no float output (getMinBufferSize says -4 for it).
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate / 5) * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build().also { track = it }
        }
        if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
        val gain = io.github.sirruf.ember.audio.Sound.voice(context) / 100f
        val pcm = ShortArray(samples.size) { (samples[it] * gain).coerceIn(-1f, 1f).let { x -> (x * 32767).toInt().toShort() } }
        var off = 0
        while (off < pcm.size && gen == generation) {
            val n = t.write(pcm, off, minOf(4096, pcm.size - off), AudioTrack.WRITE_BLOCKING)
            if (n <= 0) break
            off += n
        }
    }

    private fun finish() {
        track?.let { runCatching { it.stop() } } // streaming: stop() plays out what is buffered
        _speaking.value = false
        onStopped()
    }

    /** Cut off at once. */
    fun stop() {
        if (!_speaking.value) return
        generation++
        job?.cancel()
        track?.let { runCatching { it.pause(); it.flush() } }
        _speaking.value = false
        onStopped()
    }

    companion object {
        /** The voice for a sentence: Cyrillic is Russian, the rest is [latin] (en or es, decided on the whole text). */
        fun voiceOf(sentence: String, latin: String): String = if (sentence.any { it in 'а'..'я' || it in 'А'..'Я' || it == 'ё' || it == 'Ё' }) "ru" else latin

        /** Spanish or English: its own letters, then the small words; [default] when neither says anything. */
        fun isSpanish(text: String, default: Boolean): Boolean {
            if (text.any { it in "ñÑ¿¡" }) return true
            val w = text.lowercase().split(Regex("[^\\p{L}]+"))
            val es = w.count { it in ES_WORDS }
            val en = w.count { it in EN_WORDS }
            return if (es == en) default else es > en
        }
        private val ES_WORDS = setOf("el", "la", "los", "las", "de", "del", "que", "y", "en", "un", "una", "es", "está", "por", "para", "con", "se", "al", "tu", "te", "hay")
        private val EN_WORDS = setOf("the", "of", "and", "to", "in", "is", "are", "it", "you", "your", "for", "with", "on", "at", "this", "that", "will", "was")

        /** No markdown, links or emoji in speech. */
        fun clean(t: String): String = t
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("[*_#`>|~\\[\\]]"), "")
            .replace(Regex("[\\p{So}\\p{Cn}\\x{1F000}-\\x{1FFFF}]"), "")
            .replace(Regex("\\s+"), " ").trim()

        /** Sentences, long ones split at commas, so the first sound comes quickly. */
        fun sentences(t: String): List<String> = Regex("[^.!?…;\\n]+[.!?…;]*").findAll(t).map { it.value.trim() }
            .filter { it.any(Char::isLetterOrDigit) }
            .flatMap { s -> if (s.length <= 160) listOf(s) else s.split(Regex("(?<=,)\\s+")).filter { it.isNotBlank() } }
            .toList()
    }
}
