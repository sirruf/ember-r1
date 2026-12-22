package io.github.sirruf.ember.tools

import android.content.Context
import io.github.sirruf.ember.contacts.Contact
import io.github.sirruf.ember.contacts.Contacts
import io.github.sirruf.ember.phone.Calls
import io.github.sirruf.ember.phone.Voice
import io.github.sirruf.ember.sms.Sms
import io.github.sirruf.ember.ui.t
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The assistant's SMS, calls and contacts. Reading and finding run at once; sending an SMS and calling wait for the
 * person's press on the R1 ([ask] gives the question, [run] after the press does it). Answers go to the model, in Russian.
 */
object PhoneTools {
    val NAMES = setOf("sms_read", "sms_send", "call", "contact_find", "contact_add")
    /** These do something outside the R1 and wait for the press. */
    val CONFIRM = setOf("sms_send", "call")

    /** A person or a number the model named → the number to use and how to say who it is. */
    data class Target(val number: String, val who: String)

    /** [to]: a number, or a name from the contacts; [label]: mobile/work/home/other when a person has several. Else the reason. */
    fun resolve(list: List<Contact>, to: String, label: String, same: (String, String) -> Boolean, pretty: (String) -> String): Result<Target> {
        val q = to.trim()
        if (q.isEmpty()) return Result.failure(IllegalArgumentException("не указано, кому"))
        if (q.none { it.isLetter() }) {
            val n = Sms.cleanNumber(q) ?: return Result.failure(IllegalArgumentException("это не похоже на номер: $q"))
            return Result.success(Target(n, Contacts.find(list, n, same)?.name ?: pretty(n)))
        }
        val found = find(list, q)
        val k = when {
            found.isEmpty() -> return Result.failure(IllegalArgumentException("в контактах нет «$q». Попроси номер или добавь контакт (contact_add)"))
            found.size > 1 && found.none { it.name.equals(q, true) } ->
                return Result.failure(IllegalArgumentException("подходят несколько: " + found.take(5).joinToString("; ") { it.name } + ". Уточни у человека, кого он имел в виду"))
            else -> found.firstOrNull { it.name.equals(q, true) } ?: found.first()
        }
        if (k.phones.isEmpty()) return Result.failure(IllegalArgumentException("у контакта «${k.name}» нет номера"))
        val p = k.phones.firstOrNull { label.isNotBlank() && it.label == label.trim().lowercase() }
            ?: if (k.phones.size == 1 || label.isBlank()) k.phones.firstOrNull { it.label == "mobile" } ?: k.phones.first()
            else return Result.failure(IllegalArgumentException("у «${k.name}» нет номера «$label»; есть: " + k.phones.joinToString { it.label }))
        val many = k.phones.size > 1
        return Result.success(Target(p.number, if (many) "${k.name} (${labelRu(p.label)})" else k.name))
    }

    /** Contacts whose name has every word of [q], or whose number has its digits. */
    fun find(list: List<Contact>, q: String): List<Contact> {
        val digits = q.filter(Char::isDigit)
        val words = q.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        return list.filter { k ->
            (words.isNotEmpty() && q.any(Char::isLetter) && words.all { w -> k.name.lowercase().contains(w) }) ||
                (digits.length >= 3 && k.phones.any { it.number.filter(Char::isDigit).contains(digits) })
        }
    }

    private fun labelRu(l: String) = when (l) { "work" -> "рабочий"; "home" -> "домашний"; "other" -> "другой"; else -> "мобильный" }

    private fun target(c: Context, a: JSONObject) =
        resolve(Contacts.load(c), a.optString("to"), a.optString("label"), Sms::sameNumber) { Sms.pretty(c, it) }

    /** The question for the press, or null and the reason it cannot be done (then nothing waits). */
    fun ask(c: Context, n: String, a: JSONObject): Pair<String?, String?> {
        if (n == "call" && !Voice.can.value) return null to "звонки сейчас недоступны: сеть не пускает R1 в голосовую связь (нет VoLTE). SMS работают"
        if (n == "sms_send" && !Sms.isDefault(c)) return null to "SMS недоступны: R1 не приложение SMS по умолчанию"
        val tg = target(c, a).getOrElse { return null to "ошибка: ${it.message}" }
        return when (n) {
            "sms_send" -> {
                val text = a.optString("text").trim()
                if (text.isEmpty()) null to "ошибка: пустой текст"
                else t("tool.ask.sms", "who" to tg.who, "text" to text.take(70) + if (text.length > 70) "…" else "") to null
            }
            else -> t("tool.ask.call", "who" to tg.who) to null
        }
    }

    suspend fun run(c: Context, n: String, a: JSONObject, zone: ZoneId): String = when (n) {
        "contact_find" -> {
            val q = a.optString("query").trim()
            val list = Contacts.load(c)
            val found = if (q.isEmpty()) list else find(list, q)
            if (list.isEmpty()) "контактов нет"
            else if (found.isEmpty()) "никого не нашлось по «$q». Всего контактов: ${list.size}"
            else found.take(20).joinToString("\n") { k -> k.name + ": " + k.phones.joinToString(", ") { "${Sms.pretty(c, it.number)} (${labelRu(it.label)})" }.ifEmpty { "без номера" } } +
                if (found.size > 20) "\n…и ещё ${found.size - 20}" else ""
        }
        "contact_add" -> {
            val name = a.optString("name").trim()
            val num = Sms.cleanNumber(a.optString("number"))
            val label = a.optString("label").trim().lowercase().takeIf { it in Contacts.LABELS } ?: "mobile"
            when {
                name.isEmpty() -> "ошибка: нет имени"
                a.optString("number").isNotBlank() && num == null -> "ошибка: это не похоже на номер: ${a.optString("number")}"
                else -> {
                    val old = Contacts.load(c).firstOrNull { it.name.equals(name, true) }
                    val k = old ?: Contacts.add(c, name)
                    if (num != null) { Contacts.addPhone(c, k.id, num); Contacts.setLabel(c, k.id, num, label) }
                    val now = Contacts.byId(c, k.id)
                    (if (old != null) "к контакту «${k.name}» добавлено" else "контакт «${k.name}» сохранён") +
                        (now?.phones?.takeIf { it.isNotEmpty() }?.let { ps -> ": " + ps.joinToString(", ") { "${Sms.pretty(c, it.number)} (${labelRu(it.label)})" } } ?: ", без номера")
                }
            }
        }
        "sms_read" -> {
            val who = a.optString("from").trim()
            val limit = a.optInt("limit", 10).coerceIn(1, 20)
            val fmt = DateTimeFormatter.ofPattern("dd.MM HH:mm")
            fun at(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(fmt)
            if (who.isEmpty()) {
                val ts = Sms.threads(c).orEmpty().take(limit)
                if (ts.isEmpty()) "переписок нет"
                else ts.joinToString("\n") { th ->
                    "${Contacts.nameFor(c, th.address)} — ${at(th.at)}" + (if (th.unread > 0) ", новых ${th.unread}" else "") + ": " +
                        (if (th.mine) "ты: " else "") + th.last.take(160)
                }
            } else {
                val tg = target(c, JSONObject().put("to", who)).getOrElse { return "ошибка: ${it.message}" }
                val th = Sms.threadOf(c, tg.number)
                val ms = Sms.messages(c, th?.address ?: tg.number).takeLast(limit)
                if (ms.isEmpty()) "с ${tg.who} переписки нет"
                else "переписка с ${tg.who}:\n" + ms.joinToString("\n") { m -> "${at(m.at)} " + (if (!m.mine) "${tg.who}: " else "ты: ") + m.body.take(300) }
            }
        }
        // After the press only.
        "sms_send" -> {
            val tg = target(c, a).getOrElse { return "ошибка: ${it.message}" }
            if (Sms.send(c, tg.number, a.optString("text").trim())) "SMS отправлено: ${tg.who}" else "ошибка: SMS не ушло"
        }
        "call" -> {
            val tg = target(c, a).getOrElse { return "ошибка: ${it.message}" }
            if (Calls.dial(c, tg.number)) "звоню: ${tg.who}" else "ошибка: не удалось позвонить"
        }
        else -> "ошибка: нет такого инструмента"
    }
}
