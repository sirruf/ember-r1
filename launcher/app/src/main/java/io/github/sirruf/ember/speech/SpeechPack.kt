package io.github.sirruf.ember.speech

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import io.github.sirruf.ember.net.R1Client
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

data class PackFile(val name: String, val size: Long, val sha256: String)

sealed interface PackState {
    data object Missing : PackState
    data object WaitingWifi : PackState
    data class Loading(val percent: Int) : PackState
    data object Ready : PackState
}

/**
 * Spanish speech, too big for the APK: fetched from our server over Wi-Fi once Spanish is chosen, then works offline.
 * The hashes are here, in the signed APK, so a swapped file on the server or on the way is refused.
 * Recognition: Kroko es (CC-BY-SA 4.0, Banafo); voice: Piper es_MX claude (Apache-2.0).
 */
object SpeechPack {
    val FILES = listOf(
        PackFile("encoder.onnx", 154878102L, "2d9f5ef87d1a5257f8a6687e21501c56f3aa2fcbfcfab9364dcc4ce4e06ae81b"),
        PackFile("decoder.onnx", 617488L, "d4ce176b94b25f7acc88717bc3f704fcf5d6e131aaac2e0cabab3885541181ee"),
        PackFile("joiner.onnx", 336817L, "dae35df88d676e320fcdb99217328e66dcf722bf11b0f2459e14ddb5b982ded5"),
        PackFile("tokens.txt", 6385L, "1be5e0a58e05d06d327df4c6b7b5e4f8aba01da6981eb016fcaceafc6a56680f"),
        PackFile("voice.onnx", 18304617L, "6aa528726d93cf32ee95dd214e2f9708dc956b3e8d3929a9f6fb9ea4a41ed743"),
        PackFile("voice-tokens.txt", 940L, "ef3a7e4a8d1af0c9d4dc45aaae1a6242ebe24a7ed6f3d025a49eb29682784c6d"),
    )
    private val total = FILES.sumOf { it.size }
    private val _state = MutableStateFlow<PackState>(PackState.Missing)
    val state: StateFlow<PackState> = _state.asStateFlow()
    val ready: Boolean get() = _state.value == PackState.Ready
    private var job: Job? = null
    private lateinit var dir: File

    fun path(name: String): String = File(dir, name).path

    fun init(context: Context) {
        dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "speech/es")
        if (missing().isEmpty()) _state.value = PackState.Ready
    }

    /** A file gets its name only after its hash matched ([fetch]), so the size is enough here. */
    private fun missing() = FILES.filter { File(dir, it.name).length() != it.size }

    /** Fetch what is missing while [wanted]; the pause lets a person step past Spanish in the settings without a download. */
    @Synchronized fun ensure(context: Context, client: R1Client, scope: CoroutineScope, wanted: () -> Boolean, onReady: () -> Unit) {
        if (ready || job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            delay(STEP_PAST_MS)
            dir.mkdirs()
            var pause = RETRY_MS
            try {
                while (wanted()) {
                    val next = missing().firstOrNull() ?: break
                    if (!wifi(context)) { _state.value = PackState.WaitingWifi; delay(RETRY_MS); continue }
                    if (fetch(client, next)) pause = RETRY_MS else { delay(pause); pause = minOf(pause * 2, RETRY_MAX_MS) }
                }
            } finally {
                _state.value = if (missing().isEmpty()) PackState.Ready else PackState.Missing
            }
            if (ready) onReady()
        }
    }

    private suspend fun fetch(client: R1Client, f: PackFile): Boolean {
        val part = File(dir, f.name + ".part")
        val had = total - missing().sumOf { it.size }
        _state.value = PackState.Loading(percent(had, total))
        return try {
            val got = client.download("/v1/speech/pack/es/${f.name}", part) { n -> _state.value = PackState.Loading(percent(had + n, total)) }
            got == f.sha256 && part.renameTo(File(dir, f.name))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            android.util.Log.w("EmberAsr", "speech pack: ${f.name}", e); false
        } finally { part.delete() }
    }

    internal fun percent(done: Long, of: Long): Int = (done * 100 / of).toInt().coerceIn(0, 99)

    private fun wifi(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private const val STEP_PAST_MS = 5_000L
    private const val RETRY_MS = 30_000L
    private const val RETRY_MAX_MS = 30 * 60_000L
}
