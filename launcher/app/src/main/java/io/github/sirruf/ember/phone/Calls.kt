package io.github.sirruf.ember.phone

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.DisconnectCause
import android.telecom.InCallService
import android.telecom.TelecomManager
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class CallPhase { Ringing, Dialing, Active, Held, Ended }

/** The call on the line. [since] — when it was answered (for the timer); [earpiece] — the R1 can switch from the speaker. */
data class CallNow(val number: String, val phase: CallPhase, val incoming: Boolean, val since: Long? = null,
                   val muted: Boolean = false, val speaker: Boolean = true, val earpiece: Boolean = false)

/** A call that went: [missed] — it rang and nobody answered. */
data class CallEnded(val number: String, val missed: Boolean)

/**
 * Calls through Android's Telecom, the launcher as the default phone app (the role from EMBER 0.1.11's overlay):
 * [CallService] gets each call, this keeps the one on the line and acts on it. One call at a time: a second one
 * while talking goes as the system decides (busy / waiting), the screen follows the first.
 */
object Calls {
    private val _now = MutableStateFlow<CallNow?>(null)
    val now: StateFlow<CallNow?> = _now
    private val _ended = MutableSharedFlow<CallEnded>(extraBufferCapacity = 4)
    val ended: SharedFlow<CallEnded> = _ended

    @Volatile private var call: Call? = null
    @Volatile private var service: InCallService? = null
    @Volatile private var answered = false
    private val main = Handler(Looper.getMainLooper())

    private val callback = object : Call.Callback() {
        override fun onStateChanged(c: Call, state: Int) = update(c)
        override fun onDetailsChanged(c: Call, details: Call.Details) = update(c)
    }

    private fun roles(c: Context) = c.getSystemService(RoleManager::class.java)
    fun available(c: Context) = runCatching { roles(c).isRoleAvailable(RoleManager.ROLE_DIALER) }.getOrDefault(false)
    fun isDefault(c: Context) = runCatching { roles(c).isRoleHeld(RoleManager.ROLE_DIALER) }.getOrDefault(false)
    fun roleIntent(c: Context): Intent = roles(c).createRequestRoleIntent(RoleManager.ROLE_DIALER)

    internal fun added(s: InCallService, c: Call) {
        if (call != null && call != c) return
        service = s; call = c; answered = false
        main.removeCallbacksAndMessages(null)
        c.registerCallback(callback)
        update(c)
    }

    internal fun removed(c: Call) {
        if (c != call) return
        c.unregisterCallback(callback)
        val last = _now.value
        val missed = c.details.disconnectCause?.code == DisconnectCause.MISSED || (last?.incoming == true && !answered && last.phase == CallPhase.Ringing)
        last?.let { _ended.tryEmit(CallEnded(it.number, missed && !rejected)) }
        rejected = false
        call = null
        // «Завершён» stays a moment, then the screen goes.
        _now.value = last?.copy(phase = CallPhase.Ended)
        main.postDelayed({ if (call == null) _now.value = null }, 1500)
    }

    internal fun audio(state: CallAudioState?) {
        state ?: return
        _now.value = _now.value?.copy(muted = state.isMuted, speaker = state.route == CallAudioState.ROUTE_SPEAKER,
            earpiece = state.supportedRouteMask and CallAudioState.ROUTE_EARPIECE != 0)
    }

    private fun update(c: Call) {
        val number = c.details.handle?.schemeSpecificPart.orEmpty()
        val phase = when (c.details.state) {
            Call.STATE_RINGING -> CallPhase.Ringing
            Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_NEW, Call.STATE_SELECT_PHONE_ACCOUNT, Call.STATE_PULLING_CALL -> CallPhase.Dialing
            Call.STATE_ACTIVE -> CallPhase.Active
            Call.STATE_HOLDING -> CallPhase.Held
            else -> CallPhase.Ended
        }
        if (phase == CallPhase.Active) answered = true
        val was = _now.value
        val incoming = c.details.callDirection == Call.Details.DIRECTION_INCOMING
        _now.value = CallNow(number, phase, incoming,
            since = if (phase == CallPhase.Active) was?.since ?: System.currentTimeMillis() else was?.since,
            muted = was?.muted ?: false, speaker = was?.speaker ?: true, earpiece = was?.earpiece ?: false)
    }

    @Volatile private var rejected = false
    fun answer() { call?.answer(0) }
    fun reject() { rejected = true; call?.reject(false, null) }
    fun hangup() { call?.disconnect() }
    fun mute(on: Boolean) { service?.setMuted(on) }
    fun speaker(on: Boolean) { service?.setAudioRoute(if (on) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_WIRED_OR_EARPIECE) }

    /** The voice volume of the call, 0..max. */
    fun volume(c: Context): Pair<Int, Int> {
        val am = c.getSystemService(AudioManager::class.java)
        return am.getStreamVolume(AudioManager.STREAM_VOICE_CALL) to am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
    }
    /** One step louder; past the top it goes back to the quietest. */
    fun louder(c: Context) {
        val am = c.getSystemService(AudioManager::class.java)
        val (v, max) = volume(c)
        am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, if (v >= max) 1 else v + 1, 0)
    }

    /** Call [number]. False — not allowed (no role yet) or no telephony. */
    fun dial(c: Context, number: String): Boolean {
        if (c.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return false
        return runCatching { c.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), Bundle()); true }.getOrDefault(false)
    }
}

/** Telecom's way to us: every call, its audio. The launcher shows it (MainActivity comes up for a ringing call). */
class CallService : InCallService() {
    override fun onCallAdded(call: Call) {
        Calls.added(this, call)
        runCatching {
            startActivity(Intent(this, io.github.sirruf.ember.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA, true))
        }
    }
    override fun onCallRemoved(call: Call) = Calls.removed(call)
    override fun onCallAudioStateChanged(audioState: CallAudioState?) = Calls.audio(audioState)

    companion object { const val EXTRA = "ember_call" }
}
