package io.github.sirruf.ember.data

import io.github.sirruf.ember.net.HttpError
import io.github.sirruf.ember.net.R1Client
import io.github.sirruf.ember.ui.t
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The «Core» dot on the status line: are we paired and does the paired server answer. [network] — host or why not. */
data class LinkState(val coreConnected: Boolean, val network: String)

/**
 * Polls the signed `/v1/me` while paired: the cheapest call that proves the key and the channel work.
 * Online: every [periodMs]. Offline: soon again ([RETRY_MS], then [periodMs]), and at once on [kick] —
 * the launcher kicks it when the system has a network, so after boot or a reconnect «OFFLINE» lasts seconds, not a minute.
 * Screen off ([asleep]): every [SLEEP_MS] only (nobody looks at the dot; each check wakes Wi-Fi); screen on kicks it.
 */
class LinkMonitor(
    private val client: R1Client,
    private val scope: CoroutineScope,
    private val periodMs: Long = 60_000,
) {
    private val _link = MutableStateFlow(LinkState(coreConnected = false, network = t("link.not_paired")))
    val link: StateFlow<LinkState> = _link.asStateFlow()

    private var poller: Job? = null
    private val kicks = Channel<Unit>(Channel.CONFLATED)

    /** The screen is off: check rarely. Turning it back on: set false and [kick]. */
    @Volatile var asleep = false

    fun start() {
        poller?.cancel()
        poller = scope.launch {
            var fails = 0
            while (isActive) {
                refresh()
                fails = if (_link.value.coreConnected) 0 else fails + 1
                withTimeoutOrNull(nextWait(fails, periodMs, asleep)) { kicks.receive() }
            }
        }
    }

    /** Check now (a network came up), without waiting for the next poll. */
    fun kick() { kicks.trySend(Unit) }

    fun reset() {
        _link.value = LinkState(false, t("link.not_paired"))
    }

    suspend fun refresh() {
        val p = client.pairing() ?: return reset()
        val host = p.url.removePrefix("https://")
        try {
            client.signed("GET", "/v1/me")
            _link.value = LinkState(true, host)
        } catch (e: HttpError) {
            _link.value = LinkState(false, when (e.code) {
                "revoked" -> t("link.revoked")
                "expired" -> t("link.key_expired")
                else -> t("link.error", "status" to e.status)
            })
        } catch (e: Exception) {
            android.util.Log.w("EmberLink", "link check failed", e)
            _link.value = LinkState(false, t("common.offline"))
        }
    }
}

private val RETRY_MS = longArrayOf(3_000, 5_000, 10_000, 20_000, 30_000)

internal const val SLEEP_MS = 15 * 60_000L

/** How long to wait after [fails] failed checks in a row (0 = online); with the screen off ([asleep]) — [SLEEP_MS]. */
internal fun nextWait(fails: Int, periodMs: Long, asleep: Boolean = false): Long = when {
    asleep -> maxOf(periodMs, SLEEP_MS)
    fails <= 0 -> periodMs
    else -> minOf(periodMs, RETRY_MS.getOrElse(fails - 1) { periodMs })
}
