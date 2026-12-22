package io.github.sirruf.ember.sms

import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.provider.Telephony
import android.telephony.SmsMessage
import io.github.sirruf.ember.ui.t

/** A text for us (SMS_DELIVER: only the default SMS app gets it, and it alone stores it). */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        val parts = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(i) }.getOrNull()?.filterNotNull().orEmpty()
        if (parts.isEmpty()) return
        val from = parts[0].displayOriginatingAddress ?: parts[0].originatingAddress ?: return
        val body = parts.joinToString("") { it.displayMessageBody ?: it.messageBody ?: "" }
        runCatching {
            c.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, ContentValues().apply {
                put(Telephony.Sms.ADDRESS, from); put(Telephony.Sms.BODY, body)
                put(Telephony.Sms.DATE, System.currentTimeMillis()); put(Telephony.Sms.DATE_SENT, parts[0].timestampMillis)
                put(Telephony.Sms.READ, 0); put(Telephony.Sms.SEEN, 0); put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                i.getIntExtra("subscription", -1).takeIf { it >= 0 }?.let { put(Telephony.Sms.SUBSCRIPTION_ID, it) }
            })
        }
        Sms.came(SmsIncoming(from, body))
    }
}

/** An MMS (WAP push): the R1 does not show them; the shade says one came. */
class MmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { Sms.note(t("sms.mms_came")) }
}

/** The sent and delivery reports of a text we sent: its row moves to sent / failed, delivered. */
class SmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val row = i.data ?: return
        when (i.action) {
            Sms.ACTION_SENT -> Sms.moved(c, row, ContentValues().apply {
                put(Telephony.Sms.TYPE, if (resultCode == Activity.RESULT_OK) Telephony.Sms.MESSAGE_TYPE_SENT else Telephony.Sms.MESSAGE_TYPE_FAILED)
                if (resultCode == Activity.RESULT_OK) put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_PENDING)
            })
            Sms.ACTION_DELIVERED -> {
                val pdu = i.getByteArrayExtra("pdu") ?: return
                val st = runCatching { SmsMessage.createFromPdu(pdu, i.getStringExtra("format")).status }.getOrNull() ?: return
                // GSM: 0 done, 0x20.. still trying, 0x40.. failed (3GPP TS 23.040).
                val v = when { st < 0x20 -> Telephony.Sms.STATUS_COMPLETE; st >= 0x40 -> Telephony.Sms.STATUS_FAILED; else -> Telephony.Sms.STATUS_PENDING }
                Sms.moved(c, row, ContentValues().apply { put(Telephony.Sms.STATUS, v) })
            }
        }
    }
}

/** «Reply with a text» to an incoming call (the system asks the default SMS app). */
class RespondService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val to = i?.data?.schemeSpecificPart?.let(Sms::cleanNumber)
        val text = i?.getStringExtra(Intent.EXTRA_TEXT)
        if (to != null && !text.isNullOrBlank()) Sms.send(this, to, text)
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
