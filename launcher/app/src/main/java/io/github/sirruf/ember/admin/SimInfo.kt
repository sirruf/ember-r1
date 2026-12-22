package io.github.sirruf.ember.admin

import android.annotation.SuppressLint
import android.content.Context
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager

/**
 * IMEI, ICCID and the phone number for Settings → Связь. Since Android 10 they are given only to a device owner or to
 * a privileged app with READ_PRIVILEGED_PHONE_STATE; the launcher is not the device owner on EMBER (no device admin in
 * the image), so the image allowlists that permission for it (EMBER 0.1.10+). Null — unknown (many SIMs carry no number).
 */
@SuppressLint("MissingPermission", "HardwareIds")
object SimInfo {
    private fun tm(c: Context) = c.getSystemService(TelephonyManager::class.java)
    private fun sm(c: Context) = c.getSystemService(SubscriptionManager::class.java)

    fun imei(c: Context): String? = runCatching { tm(c)?.imei }.getOrNull()?.takeIf { it.isNotBlank() }

    fun iccid(c: Context): String? = runCatching { sm(c).activeSubscriptionInfoList?.firstOrNull()?.iccId }
        .getOrNull()?.takeIf { it.isNotBlank() }

    fun number(c: Context): String? = runCatching {
        sm(c).getPhoneNumber(SubscriptionManager.getDefaultSubscriptionId()).takeIf { it.isNotBlank() } ?: tm(c)?.line1Number
    }.getOrNull()?.takeIf { it.isNotBlank() }
}
