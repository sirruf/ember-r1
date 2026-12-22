package io.github.sirruf.ember.phone

import android.content.Context
import android.os.Build
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.telephony.ims.ImsMmTelManager
import android.telephony.ims.feature.MmTelFeature
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Whether the R1 can call now: voice over LTE registered (IMS), or an old 2G/3G network that carries voice itself.
 * On LTE without IMS (Boost on AT&T: the network does not take the R1's IMEI) calls go nowhere, so the launcher
 * hides them. Watched live: a SIM that gets VoLTE shows the calls again.
 */
object Voice {
    private val _can = MutableStateFlow(false)
    val can: StateFlow<Boolean> = _can
    @Volatile private var ims = false
    @Volatile private var cs = false
    @Volatile private var started = false

    fun start(c: Context) {
        if (started) return
        started = true
        if (Build.HARDWARE.contains("ranchu")) { _can.value = true; return } // the emulator calls without IMS
        val app = c.applicationContext
        val main = app.mainExecutor
        val tm = app.getSystemService(TelephonyManager::class.java) ?: return
        runCatching {
            tm.registerTelephonyCallback(main, object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
                override fun onServiceStateChanged(s: ServiceState) { cs = circuitVoice(s); post() }
            })
        }.onFailure { Log.w("R1Voice", "service state: $it") }
        val sub = SubscriptionManager.getDefaultVoiceSubscriptionId().takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
            ?: SubscriptionManager.getDefaultSubscriptionId()
        runCatching {
            app.getSystemService(android.telephony.ims.ImsManager::class.java).getImsMmTelManager(sub).registerMmTelCapabilityCallback(main, object : ImsMmTelManager.CapabilityCallback() {
                override fun onCapabilitiesStatusChanged(cap: MmTelFeature.MmTelCapabilities) {
                    ims = cap.isCapable(MmTelFeature.MmTelCapabilities.CAPABILITY_TYPE_VOICE); post()
                }
            })
        }.onFailure { Log.w("R1Voice", "ims: $it") }
    }

    private fun post() {
        val v = ims || cs
        if (v != _can.value) Log.i("R1Voice", "calls ${if (v) "on" else "off"} (ims=$ims cs=$cs)")
        _can.value = v
    }

    /** Voice on a network that is not LTE/NR: GSM, UMTS and the like carry calls without IMS. */
    private fun circuitVoice(s: ServiceState): Boolean {
        if (s.state != ServiceState.STATE_IN_SERVICE) return false
        val voice = s.networkRegistrationInfoList.firstOrNull { it.domain and android.telephony.NetworkRegistrationInfo.DOMAIN_CS != 0 &&
            it.transportType == android.telephony.AccessNetworkConstants.TRANSPORT_TYPE_WWAN } ?: return false
        if (!voice.isRegistered) return false
        return voice.accessNetworkTechnology !in setOf(TelephonyManager.NETWORK_TYPE_LTE, TelephonyManager.NETWORK_TYPE_NR,
            TelephonyManager.NETWORK_TYPE_IWLAN, TelephonyManager.NETWORK_TYPE_UNKNOWN)
    }
}
