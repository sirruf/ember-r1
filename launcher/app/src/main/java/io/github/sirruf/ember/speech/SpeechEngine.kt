package io.github.sirruf.ember.speech

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

sealed interface SpeechUpdate {
    /** Text so far, shown live while the button is held. */
    data class Partial(val text: String) : SpeechUpdate
    /** Text after release; the person confirms it before anything is written. */
    /** [pcm]: the phrase as 16 kHz mono 16-bit little-endian, for the server's clean pass (null — not kept). */
    data class Final(val text: String, val pcm: ByteArray? = null) : SpeechUpdate
    data class Failed(val reason: String) : SpeechUpdate
}

/**
 * Speech to text, swappable. Plan:
 *  - on the R1 itself: a streaming model (sherpa-onnx or Vosk small-ru) gives live partials offline,
 *    audio never leaves the device;
 *  - optional refine step: on confirm, the audio goes to the paired server (its own ASR model) for a clean
 *    text of long answers; without Core the on-device draft stays.
 * The choice of model is made by a benchmark on the device (CPU: 8x Cortex-A53, no NPU).
 * No TTS: answers are shown as text.
 */
interface SpeechEngine {
    /** Starts recording; the flow ends after [Final] or [Failed]. */
    fun listen(): Flow<SpeechUpdate>
    /** Button released: finish and emit [Final]. */
    fun stop()
    /** Wheel turned while recording: drop everything. */
    fun cancel()
}

/** Stand-in until the on-device model lands: types out a phrase word by word. */
class FakeSpeechEngine(
    private val phrase: String = "да, переносим на пятницу",
    private val wordMs: Long = 250,
) : SpeechEngine {
    @Volatile private var stopRequested = false
    @Volatile private var cancelRequested = false

    override fun listen(): Flow<SpeechUpdate> = callbackFlow {
        stopRequested = false
        cancelRequested = false
        val words = phrase.split(" ")
        val job = launch {
            var shown = 0
            while (!stopRequested && !cancelRequested) {
                if (shown < words.size) {
                    shown++
                    trySend(SpeechUpdate.Partial(words.take(shown).joinToString(" ")))
                }
                delay(wordMs)
            }
            if (!cancelRequested) trySend(SpeechUpdate.Final(words.take(shown.coerceAtLeast(1)).joinToString(" ")))
            close()
        }
        awaitClose { job.cancel() }
    }

    override fun stop() { stopRequested = true }
    override fun cancel() { cancelRequested = true }
}
