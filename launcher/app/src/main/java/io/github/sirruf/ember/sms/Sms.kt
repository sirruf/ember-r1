package io.github.sirruf.ember.sms

import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/** One conversation: the latest message of a number. */
data class SmsThread(val address: String, val ids: List<Long>, val last: String, val at: Long, val unread: Int, val mine: Boolean)

/** One message. [box]: Telephony.Sms.MESSAGE_TYPE_* (1 in, 2 sent, 4 sending, 5 failed, 6 queued); [delivered] from the report. */
data class SmsMsg(val id: Long, val body: String, val at: Long, val box: Int, val delivered: Boolean) {
    val mine get() = box != Telephony.Sms.MESSAGE_TYPE_INBOX
}

/** A text that came in (the view model makes a note and a sound of it). */
data class SmsIncoming(val address: String, val body: String)

/**
 * SMS through the system's own store (content://sms), as the default SMS app: the launcher writes what comes in
 * ([SmsDeliverReceiver]) and what it sends; the sent and delivery reports update the row ([SmsSentReceiver]).
 * The SMS role comes from EMBER 0.1.11 (its overlay turns SMS on and names the launcher the default app).
 */
object Sms {
    const val ACTION_SENT = "io.github.sirruf.ember.SMS_SENT"
    const val ACTION_DELIVERED = "io.github.sirruf.ember.SMS_DELIVERED"

    private val _version = MutableStateFlow(0)
    /** Grows on every change of the store: the screens query again. */
    val version: StateFlow<Int> = _version
    private val _incoming = MutableSharedFlow<SmsIncoming>(extraBufferCapacity = 8)
    val incoming: SharedFlow<SmsIncoming> = _incoming
    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Lines for the shade (an MMS that cannot be shown). */
    val notes: SharedFlow<String> = _notes

    @Volatile private var watching = false

    /** Watch the store once (another app or the system may write to it too). */
    fun watch(c: Context) {
        if (watching) return
        watching = true
        runCatching {
            c.applicationContext.contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true,
                object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(self: Boolean) = changed() })
        }
    }

    fun changed() { _version.value++ }
    internal fun came(m: SmsIncoming) { _incoming.tryEmit(m); changed() }
    internal fun note(text: String) { _notes.tryEmit(text) }

    private fun roles(c: Context) = c.getSystemService(RoleManager::class.java)
    /** The system offers the SMS role at all (false on EMBER before 0.1.11: SMS off in Rabbit's overlay). */
    fun available(c: Context) = runCatching { roles(c).isRoleAvailable(RoleManager.ROLE_SMS) }.getOrDefault(false)
    fun isDefault(c: Context) = runCatching { roles(c).isRoleHeld(RoleManager.ROLE_SMS) }.getOrDefault(false)
    fun roleIntent(c: Context): Intent = roles(c).createRequestRoleIntent(RoleManager.ROLE_SMS)

    /** Conversations, newest first: one per number (thread). Null — the store cannot be read. */
    fun threads(c: Context, limit: Int = 3000): List<SmsThread>? = runCatching {
        val out = LinkedHashMap<Long, SmsThread>()
        c.contentResolver.query(Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.READ, Telephony.Sms.TYPE),
            null, null, "${Telephony.Sms.DATE} DESC LIMIT $limit")?.use { k ->
            while (k.moveToNext()) {
                val tid = k.getLong(0)
                val inbox = k.getInt(5) == Telephony.Sms.MESSAGE_TYPE_INBOX
                val unread = if (inbox && k.getInt(4) == 0) 1 else 0
                val t = out[tid]
                out[tid] = t?.copy(unread = t.unread + unread)
                    ?: SmsThread(k.getString(1).orEmpty(), listOf(tid), k.getString(2).orEmpty(), k.getLong(3), unread, !inbox)
            }
        }
        // One conversation per person: the numbers of one contact go together.
        val people = io.github.sirruf.ember.contacts.Contacts.load(c)
        val who = { a: String -> io.github.sirruf.ember.contacts.Contacts.find(people, a, ::sameNumber)?.id }
        merge(out.values.toList()) { a, b -> sameNumber(a, b) || who(a)?.let { it == who(b) } == true }
    }.getOrNull()

    /** Threads of one number written differently (+1 555…, 555…) are one conversation. */
    fun merge(ts: List<SmsThread>, same: (String, String) -> Boolean = ::sameNumber): List<SmsThread> {
        val out = mutableListOf<SmsThread>()
        for (t in ts) {
            val i = out.indexOfFirst { same(it.address, t.address) }
            if (i < 0) out += t else out[i] = out[i].copy(ids = out[i].ids + t.ids, unread = out[i].unread + t.unread)
        }
        return out
    }

    /** The conversation of [address]: its number, or any number of the same person. */
    fun threadOf(c: Context, address: String): SmsThread? {
        val ts = threads(c).orEmpty()
        ts.firstOrNull { sameNumber(it.address, address) }?.let { return it }
        val who = io.github.sirruf.ember.contacts.Contacts.of(c, address) ?: return null
        return ts.firstOrNull { t -> who.phones.any { sameNumber(it.number, t.address) } }
    }

    fun sameNumber(a: String, b: String): Boolean =
        a == b || (a.any(Char::isDigit) && b.any(Char::isDigit) && PhoneNumberUtils.areSamePhoneNumber(a, b, country()))

    private fun country() = Locale.getDefault().country.lowercase().ifBlank { "us" }

    fun unread(c: Context): Int = runCatching {
        c.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms._ID), "${Telephony.Sms.READ} = 0", null, null)?.use { it.count } ?: 0
    }.getOrDefault(0)

    /** The messages with [address], oldest first. */
    fun messages(c: Context, address: String): List<SmsMsg> = runCatching {
        val ids = threadOf(c, address)?.ids ?: return emptyList()
        val out = mutableListOf<SmsMsg>()
        c.contentResolver.query(Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.STATUS),
            "${Telephony.Sms.THREAD_ID} IN (${ids.joinToString(",")})", null, "${Telephony.Sms.DATE} ASC")?.use { k ->
            while (k.moveToNext()) out += SmsMsg(k.getLong(0), k.getString(1).orEmpty(), k.getLong(2), k.getInt(3), k.getInt(4) == Telephony.Sms.STATUS_COMPLETE)
        }
        out
    }.getOrDefault(emptyList())

    /** Everything from [address] is read now. */
    fun markRead(c: Context, address: String) {
        val ids = threadOf(c, address)?.ids ?: return
        runCatching {
            c.contentResolver.update(Telephony.Sms.CONTENT_URI, ContentValues().apply { put(Telephony.Sms.READ, 1); put(Telephony.Sms.SEEN, 1) },
                "${Telephony.Sms.THREAD_ID} IN (${ids.joinToString(",")}) AND ${Telephony.Sms.READ} = 0", null)
        }
    }

    /** The whole conversation with [address] goes. */
    fun delete(c: Context, address: String): Boolean {
        val ids = threadOf(c, address)?.ids ?: return false
        return runCatching {
            c.contentResolver.delete(Telephony.Sms.CONTENT_URI, "${Telephony.Sms.THREAD_ID} IN (${ids.joinToString(",")})", null) > 0
        }.getOrDefault(false).also { changed() }
    }

    /** A number as typed: digits, a leading +, and the * # of service codes; null — not a number. */
    fun cleanNumber(s: String): String? {
        val t = s.trim().filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        return t.takeIf { it.count(Char::isDigit) >= 3 && it.lastIndexOf('+') <= 0 }
    }

    /** A number for the eye: +1 555-123-4567 in the country of the SIM. */
    fun pretty(c: Context, number: String): String {
        val iso = runCatching { c.getSystemService(TelephonyManager::class.java).simCountryIso }.getOrNull()?.uppercase()?.ifBlank { null } ?: "US"
        return runCatching { PhoneNumberUtils.formatNumber(number, iso) }.getOrNull() ?: number
    }

    /**
     * Send [text] to [address]: the row goes into the outbox first (it shows as «sending»), the system's report moves
     * it to sent or failed. False — nothing went (no SMS on this system, no SIM).
     */
    fun send(c: Context, address: String, text: String): Boolean = runCatching {
        val sm = c.getSystemService(SmsManager::class.java) ?: return false
        val parts = sm.divideMessage(text)
        val row = c.contentResolver.insert(Telephony.Sms.Outbox.CONTENT_URI, ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address); put(Telephony.Sms.BODY, text)
            put(Telephony.Sms.DATE, System.currentTimeMillis()); put(Telephony.Sms.READ, 1); put(Telephony.Sms.SEEN, 1)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_OUTBOX); put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_NONE)
        })
        changed()
        fun report(action: String): PendingIntent = PendingIntent.getBroadcast(c, (row?.hashCode() ?: 0) + action.hashCode(),
            Intent(c, SmsSentReceiver::class.java).setAction(action).setData(row ?: Uri.EMPTY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // The reports of the last part speak for the whole message.
        val sent = ArrayList<PendingIntent?>(parts.size).apply { repeat(parts.size - 1) { add(null) }; add(report(ACTION_SENT)) }
        val delivered = ArrayList<PendingIntent?>(parts.size).apply { repeat(parts.size - 1) { add(null) }; add(report(ACTION_DELIVERED)) }
        sm.sendMultipartTextMessage(address, null, parts, sent, delivered)
        true
    }.getOrDefault(false)

    /** A sent message's row after the report. */
    internal fun moved(c: Context, row: Uri, values: ContentValues) {
        if (row == Uri.EMPTY) return
        runCatching { c.contentResolver.update(row, values, null, null) }
        changed()
    }
}
