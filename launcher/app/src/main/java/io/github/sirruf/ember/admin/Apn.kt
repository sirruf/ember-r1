package io.github.sirruf.ember.admin

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Telephony
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log

/** One access point of the SIM's operator. [own] — added on the R1 (Settings → Связь → Точка доступа). */
data class ApnEntry(val id: Long, val name: String, val apn: String, val own: Boolean)

/** A row of the APN table as far as choosing goes. */
data class ApnRow(val id: Long, val name: String, val apn: String, val type: String, val mvnoType: String, val mvnoData: String, val visible: Boolean)

/** What identifies the SIM for MVNO rows (each may be unknown). */
data class SimKey(val gid1: String? = null, val spn: String? = null, val imsi: String? = null, val iccid: String? = null)

/**
 * Settings → Связь → Точка доступа. The image has no Settings app, so the launcher keeps the APNs itself:
 * WRITE_APN_SETTINGS is in its privapp allowlist (EMBER 0.1.9+). Android picks an APN of the SIM's MCC-MNC; when
 * some rows match the SIM as an MVNO (GID1, SPN, IMSI, ICCID) only those count — the same rule as [pick].
 */
@SuppressLint("MissingPermission")
object Apn {
    private const val TAG = "EmberApn"
    /** Rows we add carry this prefix in their name: that is how they are told from the image's own. */
    const val OWN = "EMBER "

    private fun tm(c: Context) = c.getSystemService(TelephonyManager::class.java)
    private fun sub() = SubscriptionManager.getDefaultDataSubscriptionId()

    /** The SIM's APNs for internet, the image's and ours; null — the table cannot be read (an image without the permission). */
    fun list(c: Context): List<ApnEntry>? = runCatching {
        val numeric = tm(c)?.simOperator?.takeIf { it.length >= 5 } ?: return emptyList()
        val rows = mutableListOf<ApnRow>()
        c.contentResolver.query(Telephony.Carriers.CONTENT_URI,
            arrayOf("_id", "name", "apn", "type", "mvno_type", "mvno_match_data", "user_visible"),
            "numeric = ?", arrayOf(numeric), null)?.use { q ->
            while (q.moveToNext()) rows += ApnRow(q.getLong(0), q.getString(1).orEmpty(), q.getString(2).orEmpty(), q.getString(3).orEmpty(),
                q.getString(4).orEmpty(), q.getString(5).orEmpty(), q.isNull(6) || q.getInt(6) != 0)
        }
        pick(rows, simKey(c)).map { ApnEntry(it.id, it.name.removePrefix(OWN), it.apn, it.name.startsWith(OWN)) }
    }.onFailure { Log.w(TAG, "list", it) }.getOrNull()

    /** The chosen APN's id (the system's «preferred»), or null. */
    fun preferred(c: Context): Long? = prefUris().firstNotNullOfOrNull { u ->
        runCatching { c.contentResolver.query(u, arrayOf("_id"), null, null, null)?.use { q -> if (q.moveToFirst()) q.getLong(0) else null } }.getOrNull()
    }

    /** The APN the mobile data goes through now (its name as the data network reports it), or null. */
    @Suppress("DEPRECATION")
    fun inUse(c: Context): String? = runCatching {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        cm.allNetworks.firstNotNullOfOrNull { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@firstNotNullOfOrNull null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) null
            else cm.getNetworkInfo(n)?.extraInfo?.takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    /** Makes [id] the preferred APN: mobile data reconnects through it. */
    fun choose(c: Context, id: Long): Boolean = prefUris().any { u ->
        runCatching { c.contentResolver.insert(u, ContentValues().apply { put("apn_id", id) }); true }
            .onFailure { Log.w(TAG, "choose $u", it) }.getOrDefault(false)
    }

    /** Adds [apn] for this SIM only (its GID1 when it has one) and chooses it; the new id or null. */
    fun add(c: Context, apn: String): Long? = runCatching {
        val t = tm(c) ?: return null
        val numeric = t.simOperator?.takeIf { it.length >= 5 } ?: return null
        val gid1 = runCatching { t.groupIdLevel1 }.getOrNull()?.takeIf { it.isNotBlank() && it.any { ch -> ch != 'f' && ch != 'F' } }
        val v = ContentValues().apply {
            put("name", OWN + apn); put("apn", apn)
            put("numeric", numeric); put("mcc", numeric.take(3)); put("mnc", numeric.drop(3))
            put("type", "default,supl,mms,ia"); put("protocol", "IPV4V6"); put("roaming_protocol", "IPV4V6")
            if (gid1 != null) { put("mvno_type", "gid"); put("mvno_match_data", gid1) }
            put("carrier_enabled", 1); put("edited", 1)
        }
        val id = c.contentResolver.insert(Telephony.Carriers.CONTENT_URI, v)?.lastPathSegment?.toLongOrNull() ?: return null
        choose(c, id)
        id
    }.onFailure { Log.w(TAG, "add", it) }.getOrNull()

    /** Deletes one of ours (never an APN of the image). */
    fun delete(c: Context, id: Long): Boolean = runCatching {
        c.contentResolver.delete(Telephony.Carriers.CONTENT_URI, "_id = ? AND name LIKE ?", arrayOf(id.toString(), "$OWN%")) > 0
    }.onFailure { Log.w(TAG, "delete", it) }.getOrDefault(false)

    private fun prefUris() = listOf(Uri.parse("content://telephony/carriers/preferapn/subId/${sub()}"), Uri.parse("content://telephony/carriers/preferapn"))

    private fun simKey(c: Context): SimKey {
        val t = tm(c)
        return SimKey(
            gid1 = runCatching { t?.groupIdLevel1 }.getOrNull(),
            spn = runCatching { t?.simOperatorName }.getOrNull(),
            imsi = runCatching { t?.subscriberId }.getOrNull(),
            iccid = SimInfo.iccid(c),
        )
    }

    /**
     * The rows Android would use for internet: the visible ones that carry internet (type empty, `*` or `default`); of
     * them the MVNO rows matching the SIM when there are any, else the plain ones.
     */
    fun pick(rows: List<ApnRow>, sim: SimKey): List<ApnRow> {
        val net = rows.filter { r -> r.visible && r.type.split(',').map { it.trim() }.let { ts -> r.type.isBlank() || "*" in ts || "default" in ts } }
        val mvno = net.filter { it.mvnoType.isNotBlank() && matches(it.mvnoType, it.mvnoData, sim) }
        return mvno.ifEmpty { net.filter { it.mvnoType.isBlank() } }
    }

    fun matches(type: String, data: String, sim: SimKey): Boolean = when (type.lowercase()) {
        "gid" -> sim.gid1?.startsWith(data, ignoreCase = true) == true
        "spn" -> sim.spn?.equals(data, ignoreCase = true) == true
        "imsi" -> sim.imsi?.let { imsi -> data.length <= imsi.length && data.indices.all { i -> data[i].lowercaseChar() == 'x' || data[i] == imsi[i] } } == true
        "iccid" -> sim.iccid?.startsWith(data) == true
        else -> false
    }
}
