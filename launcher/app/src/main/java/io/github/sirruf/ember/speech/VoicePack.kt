package io.github.sirruf.ember.speech

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The English and Russian voices (Piper amy and irina) when the APK comes without them: public builds leave them
 * out (`bundleVoices=false`), because their training data has no clear licence to pass on. The R1 then fetches them
 * once, straight from their authors' Hugging Face exports over Wi-Fi, and speaks offline from then on. The hashes are
 * here, in the signed APK: a swapped or broken file is refused. A build that carries the voices in its assets
 * (tts/<lang>/model.onnx) never downloads.
 */
object VoicePack {
    data class Remote(val lang: String, val name: String, val url: String, val size: Long, val sha256: String)

    private const val HF = "https://huggingface.co/csukuangfj"
    val FILES = listOf(
        Remote("en", "model.onnx", "$HF/vits-piper-en_US-amy-low/resolve/main/en_US-amy-low.onnx",
            63104657L, "8275b02c37c4ce6483b26a91704807e6de0c3f0bf8068e5d3b3598ab0da4253e"),
        Remote("en", "tokens.txt", "$HF/vits-piper-en_US-amy-low/resolve/main/tokens.txt",
            763L, "42d1a69ed2b91a51928a711aa228ed9f3dc021c6d359a3e9c4f37eb1d20f80bd"),
        Remote("ru", "model.onnx", "$HF/vits-piper-ru_RU-irina-medium/resolve/main/ru_RU-irina-medium.onnx",
            63201422L, "c88536aaa9d823b20d1225e19759553bff546bc09cbf186d9d40919665be03bc"),
        Remote("ru", "tokens.txt", "$HF/vits-piper-ru_RU-irina-medium/resolve/main/tokens.txt",
            899L, "da19d3f9a439574f66c072baafced1d1c79f42d8c5981619ea9274a7ab0dbba5"),
    )
    private val total = FILES.sumOf { it.size }
    private val _state = MutableStateFlow<PackState>(PackState.Missing)
    val state: StateFlow<PackState> = _state.asStateFlow()
    /** The voices ship inside this APK's assets. */
    @Volatile var bundled = false
        private set
    private var job: Job? = null
    private lateinit var dir: File

    fun init(context: Context) {
        bundled = runCatching { context.assets.open("tts/en/model.onnx").close() }.isSuccess
        dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "speech/voices")
        if (bundled || missing().isEmpty()) _state.value = PackState.Ready
    }

    fun path(lang: String, name: String): String = File(dir, "$lang-$name").path

    /** The voice for [lang] can be loaded now (from the assets or from the download). */
    fun has(lang: String): Boolean = bundled || FILES.filter { it.lang == lang }.all { File(dir, "${it.lang}-${it.name}").length() == it.size }

    /** A file gets its name only after its hash matched ([fetch]), so the size is enough here. */
    private fun missing() = FILES.filter { File(dir, "${it.lang}-${it.name}").length() != it.size }

    /** Fetch what is missing, on Wi-Fi only; [onReady] runs once both voices are here. */
    @Synchronized fun ensure(context: Context, scope: CoroutineScope, onReady: () -> Unit) {
        if (bundled || _state.value == PackState.Ready || job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            dir.mkdirs()
            var pause = RETRY_MS
            try {
                while (true) {
                    val next = missing().firstOrNull() ?: break
                    if (!wifi(context)) { _state.value = PackState.WaitingWifi; delay(RETRY_MS); continue }
                    if (fetch(next)) pause = RETRY_MS else { delay(pause); pause = minOf(pause * 2, RETRY_MAX_MS) }
                }
            } finally {
                _state.value = if (missing().isEmpty()) PackState.Ready else PackState.Missing
            }
            if (_state.value == PackState.Ready) onReady()
        }
    }

    private fun fetch(f: Remote): Boolean {
        val part = File(dir, "${f.lang}-${f.name}.part")
        val had = total - missing().sumOf { it.size }
        _state.value = PackState.Loading(SpeechPack.percent(had, total))
        return try {
            val c = URL(f.url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000
                c.readTimeout = 30_000
                c.instanceFollowRedirects = true  // Hugging Face answers with a redirect to its file CDN (https → https)
                c.setRequestProperty("User-Agent", "ember-r1")
                if (c.responseCode != 200) return false
                val md = java.security.MessageDigest.getInstance("SHA-256")
                var n = 0L
                c.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            md.update(buf, 0, r); out.write(buf, 0, r)
                            n += r
                            if (n > f.size) return false
                            _state.value = PackState.Loading(SpeechPack.percent(had + n, total))
                        }
                    }
                }
                val hex = md.digest().joinToString("") { "%02x".format(it) }
                hex == f.sha256 && part.renameTo(File(dir, "${f.lang}-${f.name}"))
            } finally { c.disconnect() }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            android.util.Log.w("EmberTts", "voice pack: ${f.lang}/${f.name}", e); false
        } finally { part.delete() }
    }

    private fun wifi(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private const val RETRY_MS = 30_000L
    private const val RETRY_MAX_MS = 30 * 60_000L
}
