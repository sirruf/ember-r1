package io.github.sirruf.ember.contacts

import android.content.Context
import io.github.sirruf.ember.sms.Sms
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A number of a person; [label]: mobile, work, home, other. */
data class Phone(val number: String, val label: String = "mobile")

/** A person: a name and any number of numbers. */
data class Contact(val id: Long, val name: String, val phones: List<Phone>)

/**
 * The R1's own address book (files/contacts.json): typed or dictated on the R1, or imported from a vCard the owner
 * page left on the server. Names show in Messages and on the call screen; all numbers of a person are one conversation.
 */
object Contacts {
    val LABELS = listOf("mobile", "work", "home", "other")

    private val _all = MutableStateFlow<List<Contact>>(emptyList())
    val all: StateFlow<List<Contact>> = _all
    @Volatile private var loaded = false

    private fun file(c: Context) = File(c.filesDir, "contacts.json")

    fun load(c: Context): List<Contact> {
        if (!loaded) synchronized(this) {
            if (!loaded) { _all.value = runCatching { decode(file(c).readText()) }.getOrDefault(emptyList()); loaded = true }
        }
        return _all.value
    }

    private fun save(c: Context, list: List<Contact>) = synchronized(this) {
        val sorted = list.sortedBy { it.name.lowercase() }
        val f = file(c); val tmp = File(f.path + ".tmp")
        tmp.writeText(encode(sorted)); tmp.renameTo(f)
        _all.value = sorted
        Sms.changed() // names in the conversations
    }

    private fun edit(c: Context, f: (List<Contact>) -> List<Contact>) = save(c, f(load(c)))

    fun add(c: Context, name: String, number: String? = null): Contact {
        val id = (load(c).maxOfOrNull { it.id } ?: 0) + 1
        val n = Contact(id, name.trim(), listOfNotNull(number?.let { Phone(it) }))
        edit(c) { it + n }
        return n
    }
    fun rename(c: Context, id: Long, name: String) = edit(c) { l -> l.map { if (it.id == id) it.copy(name = name.trim()) else it } }
    fun addPhone(c: Context, id: Long, number: String) =
        edit(c) { l -> l.map { if (it.id == id && it.phones.none { p -> Sms.sameNumber(p.number, number) }) it.copy(phones = it.phones + Phone(number)) else it } }
    fun removePhone(c: Context, id: Long, number: String) = edit(c) { l -> l.map { if (it.id == id) it.copy(phones = it.phones.filter { p -> p.number != number }) else it } }
    /** The next label: mobile → work → home → other → mobile. */
    fun nextLabel(c: Context, id: Long, number: String) = edit(c) { l ->
        l.map { if (it.id != id) it else it.copy(phones = it.phones.map { p -> if (p.number != number) p else p.copy(label = LABELS[(LABELS.indexOf(p.label) + 1) % LABELS.size]) }) }
    }
    fun setLabel(c: Context, id: Long, number: String, label: String) = edit(c) { l ->
        l.map { if (it.id != id) it else it.copy(phones = it.phones.map { p -> if (Sms.sameNumber(p.number, number)) p.copy(label = label) else p }) }
    }
    fun delete(c: Context, id: Long) = edit(c) { l -> l.filter { it.id != id } }

    fun byId(c: Context, id: Long) = load(c).firstOrNull { it.id == id }
    /** Whose number this is. */
    fun of(c: Context, number: String): Contact? = find(load(c), number, Sms::sameNumber)
    /** The name for a number, or the number written nicely. */
    fun nameFor(c: Context, number: String): String = of(c, number)?.name ?: Sms.pretty(c, number)

    /** Add what a vCard holds; returns how many people came (new or merged). */
    fun import(c: Context, vcf: String): Int = importAll(c, parseVcf(vcf))

    fun importAll(c: Context, got: List<Contact>): Int {
        if (got.isEmpty()) return 0
        edit(c) { merge(it, got, Sms::sameNumber) }
        return got.size
    }

    // ---- pure, tested on the JVM ----

    /** A contact QR: a vCard, or a MECARD (`MECARD:N:Lee,Ann;TEL:+1555;TEL:611;;`) with every TEL in it. */
    fun parseQr(raw: String): List<Contact> {
        val t = raw.trim()
        if (!t.startsWith("MECARD:", true)) return parseVcf(t)
        val fields = t.substring(7).split(Regex("(?<!\\\\);")).mapNotNull { f -> f.indexOf(':').takeIf { it > 0 }?.let { f.substring(0, it).uppercase() to f.substring(it + 1).replace("\\;", ";").replace("\\,", ",").trim() } }
        val name = fields.firstOrNull { it.first == "N" }?.second?.split(',')?.reversed()?.joinToString(" ")?.trim().orEmpty()
        val phones = fields.filter { it.first == "TEL" }.mapNotNull { Sms.cleanNumber(it.second) }.distinct().map { Phone(it) }
        if (phones.isEmpty()) return emptyList()
        return listOf(Contact(0, name.ifBlank { phones.first().number }, phones))
    }

    fun find(list: List<Contact>, number: String, same: (String, String) -> Boolean): Contact? =
        list.firstOrNull { k -> k.phones.any { same(it.number, number) } }

    /** People with the same name (case aside) become one; numbers they had already are not added twice. */
    fun merge(have: List<Contact>, add: List<Contact>, same: (String, String) -> Boolean): List<Contact> {
        val out = have.toMutableList()
        var next = (have.maxOfOrNull { it.id } ?: 0) + 1
        for (n in add) {
            val i = out.indexOfFirst { it.name.equals(n.name, ignoreCase = true) }
            if (i < 0) { out += n.copy(id = next++, phones = dedupe(n.phones, same)); continue }
            val old = out[i]
            out[i] = old.copy(phones = dedupe(old.phones + n.phones, same))
        }
        return out
    }

    private fun dedupe(ps: List<Phone>, same: (String, String) -> Boolean): List<Phone> =
        ps.fold(emptyList()) { acc, p -> if (acc.any { same(it.number, p.number) }) acc else acc + p }

    /** vCard 2.1 / 3.0 / 4.0: FN (or N), every TEL with its type; folded lines and quoted-printable names too. */
    fun parseVcf(text: String): List<Contact> {
        // Unfold: a line starting with a space or tab continues the one before (and QP soft breaks «=» at the end).
        val lines = mutableListOf<String>()
        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            when {
                raw.startsWith(" ") || raw.startsWith("\t") -> if (lines.isNotEmpty()) lines[lines.size - 1] += raw.substring(1)
                lines.isNotEmpty() && lines.last().endsWith("=") && lines.last().contains("QUOTED-PRINTABLE", true) ->
                    lines[lines.size - 1] = lines.last().dropLast(1) + raw
                else -> lines += raw
            }
        }
        val out = mutableListOf<Contact>()
        var name: String? = null; var nField: String? = null; var phones = mutableListOf<Phone>(); var inCard = false
        for (l in lines) {
            val colon = l.indexOf(':'); if (colon < 0) continue
            val head = l.substring(0, colon); val value = l.substring(colon + 1)
            val params = head.split(';')
            val key = params[0].substringAfter('.').uppercase() // «item1.TEL»
            when (key) {
                "BEGIN" -> if (value.trim().equals("VCARD", true)) { inCard = true; name = null; nField = null; phones = mutableListOf() }
                "END" -> if (inCard) {
                    inCard = false
                    val nm = name?.takeIf { it.isNotBlank() } ?: nField?.split(';')?.let { p -> listOf(p.getOrNull(1), p.getOrNull(2), p.getOrNull(0)).filterNot { it.isNullOrBlank() }.joinToString(" ") }
                        ?.takeIf { it.isNotBlank() } ?: phones.firstOrNull()?.number
                    if (nm != null && phones.isNotEmpty()) out += Contact(0, nm, phones.toList())
                }
                "FN" -> name = decode(value, params)
                "N" -> nField = decode(value, params)
                "TEL" -> {
                    val num = Sms.cleanNumber(value.removePrefix("tel:")) ?: continue
                    val types = params.drop(1).flatMap { p -> p.substringAfter('=').split(',') }.map { it.trim('"').uppercase() }
                    val label = when { "CELL" in types || "MOBILE" in types || "IPHONE" in types -> "mobile"; "WORK" in types -> "work"; "HOME" in types -> "home"
                        "VOICE" in types || types.isEmpty() -> "mobile"; else -> "other" }
                    if (phones.none { it.number == num }) phones += Phone(num, label)
                }
            }
        }
        return out
    }

    private fun decode(v: String, params: List<String>): String {
        val qp = params.any { it.contains("QUOTED-PRINTABLE", true) }
        val s = if (!qp) v else {
            val bytes = java.io.ByteArrayOutputStream(); var i = 0
            while (i < v.length) {
                val hex = { ch: Char -> ch.isDigit() || ch.uppercaseChar() in 'A'..'F' }
                if (v[i] == '=' && i + 2 < v.length && hex(v[i + 1]) && hex(v[i + 2])) { bytes.write(v.substring(i + 1, i + 3).toInt(16)); i += 3 }
                else { bytes.write(v[i].code); i++ }
            }
            bytes.toString(Charsets.UTF_8.name())
        }
        return s.replace("\\,", ",").replace("\\;", ";").replace("\\n", " ").trim()
    }

    internal fun encode(l: List<Contact>): String = JSONArray().apply {
        l.forEach { k -> put(JSONObject().put("id", k.id).put("name", k.name).put("phones", JSONArray().apply { k.phones.forEach { p -> put(JSONObject().put("n", p.number).put("l", p.label)) } })) }
    }.toString()

    internal fun decode(s: String): List<Contact> {
        val a = JSONArray(s)
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i); val ps = o.optJSONArray("phones") ?: JSONArray()
            Contact(o.getLong("id"), o.getString("name"), (0 until ps.length()).map { j -> ps.getJSONObject(j).let { Phone(it.getString("n"), it.optString("l", "mobile")) } })
        }
    }
}
