package io.github.sirruf.ember.app

import io.github.sirruf.ember.input.R1Event

/** Interface sounds (res/raw/sfx_*.wav, made by tools/sfx.py). */
enum class Cue {
    Tick, TickEdge, Select, Back, ListenStart, ListenEnd, Cancel, Answer, Error, Notify, Flash,
    Shutter, Charge, BatteryLow, Mesh, Timer, Alarm, Sos, Boot;

    /** Wheel sounds: off by default (Settings → Sound). */
    val wheel: Boolean get() = this == Tick || this == TickEdge
}

/**
 * Which sound one step of the reducer makes, from the state before and after it and the effects it asked for.
 * Pure, so the rules live in tests (CuesTest), not in the screens. At most one sound per event.
 */
fun cueFor(before: UiState, after: UiState, event: UiEvent, effects: List<Effect>): Cue? {
    // The reducer clears the flash on every event: "nothing changed" means equal to that.
    val same = after == before.copy(flash = null)
    if (Effect.StartListening in effects) return Cue.ListenStart
    if (Effect.StopListening in effects) return Cue.ListenEnd
    val dropped = before.listen != null && after.listen == null
    if (Effect.CancelListening in effects || (dropped && after.flash != null && event is UiEvent.Hw)) return Cue.Cancel

    when (event) {
        is UiEvent.ChatReply -> return if (!before.chatBusy) null else if (event.text != null) Cue.Answer else Cue.Error
        is UiEvent.SpeechFailed -> return if (dropped) Cue.Error else null
        is UiEvent.SpeechFinal -> return if (dropped && event.text.isBlank()) Cue.Error else null
        is UiEvent.PortalDone -> return if (event.ok) Cue.Notify else Cue.Error
        is UiEvent.PhotoTaken, is UiEvent.SpeechPartial, is UiEvent.SpeechRefined, is UiEvent.PageRows,
        is UiEvent.ChatCompacted, UiEvent.ClearFlash -> return null
        else -> Unit
    }

    if (event is UiEvent.Hw) when (event.event) {
        R1Event.WheelUp, R1Event.WheelDown -> {
            if (effects.any { it is Effect.Shade }) return Cue.Tick // the panel changed a value
            if (after.deckSeam != 0 && before.deckSeam != after.deckSeam) return Cue.TickEdge // the deck's seam: a stop, not a step
            return if (same) Cue.TickEdge else Cue.Tick
        }
        R1Event.Press -> return when {
            after.cameraShots != before.cameraShots -> Cue.Shutter
            same -> null
            else -> Cue.Select
        }
        R1Event.Back -> return if (same) null else Cue.Back
        R1Event.Double -> return if (after.screen != before.screen || after.shade != before.shade) Cue.Select else null
        else -> return null
    }

    return when (event) {
        UiEvent.SwipeBack -> if (after.screen != before.screen || after.shade != before.shade || after.pageEdit != before.pageEdit || after.player != before.player) Cue.Back else null
        UiEvent.SwipeDown, UiEvent.SwipeUp, UiEvent.OpenPortal ->
            if (after.screen != before.screen || after.shade != before.shade) Cue.Select else null
        is UiEvent.PlayerAt -> if (after.player > before.player) Cue.Select else if (after.player < before.player) Cue.Back else null
        is UiEvent.VoiceAt -> if (after.voiceFull && !before.voiceFull) Cue.Select else if (before.voice && !after.voice) Cue.Back else null
        is UiEvent.TapDeck, is UiEvent.TapSettings, is UiEvent.TapShade, UiEvent.ChatCamera ->
            if (!same || effects.isNotEmpty()) Cue.Select else null
        is UiEvent.ChatText -> if (effects.isNotEmpty()) Cue.Select else null
        is UiEvent.Note -> Cue.Flash
        else -> null
    }
}
