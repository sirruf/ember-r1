package io.github.sirruf.ember.tools

import java.time.LocalDateTime
import java.time.LocalTime

/** What the R1 does itself, without the server. */
sealed interface Command {
    /** [day]: 0 — today was said, 1 — tomorrow, null — neither. */
    data class Alarm(val time: LocalTime, val day: Int?) : Command
    data class Timer(val seconds: Int) : Command
    /** In [minutes], or at [time] ([day] as in [Alarm]). */
    data class Remind(val text: String, val minutes: Int = 0, val time: LocalTime? = null, val day: Int? = null) : Command
    data class Note(val text: String) : Command
    data object Radio : Command
    /** [bare]: only «stop» or «enough» was said: a command while something plays, else a word for the assistant. */
    data class Stop(val bare: Boolean) : Command
    /** [to] percent, or a step [by]. */
    data class Volume(val to: Int? = null, val by: Int = 0) : Command
    data class Clock(val date: Boolean) : Command
}

/**
 * Plain commands in Russian, English and Spanish, understood here: at once and with no link.
 * A phrase counts only when every word of it is accounted for; anything left over, unclear or said in two
 * ways (an alarm «at three») is null, and the question goes to the server as before. Better one more question
 * to the server than an alarm nobody asked for.
 */
object Commands {
    const val STEP = 15

    fun parse(text: String): Command? {
        val raw = text.trim().trim(*EDGE)
        if (raw.isEmpty() || raw.length > 400) return null
        note(raw)?.let { return it }
        val s = norm(raw)
        if (s.isEmpty() || s.length > 160) return null
        return player(s) ?: clockAsked(s) ?: remind(raw) ?: timer(s) ?: alarm(s)
    }

    /** Whether the alarm rings on the day that was said: it only goes to the next such time. */
    fun fits(a: Command.Alarm, now: LocalDateTime): Boolean {
        val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), DeviceTools.nextAt(now, a.time).toLocalDate())
        return a.day == null || a.day.toLong() == days
    }

    // ---- words → a plain line ----

    private val EDGE = charArrayOf(' ', '.', ',', '!', '?', '¿', '¡', '…', '"', '«', '»', '\n')

    /** Lower case without accents, letter for letter (й is a letter of its own). */
    private fun fold(s: String) = String(CharArray(s.length) { i ->
        when (val c = s[i].lowercaseChar()) { 'ё' -> 'е'; 'á' -> 'a'; 'é' -> 'e'; 'í' -> 'i'; 'ó' -> 'o'; 'ú', 'ü' -> 'u'; 'ñ' -> 'n'; '’' -> '\''; else -> c }
    })

    private const val POLITE = "пожалуйста|плиз|слушай|давай|а ну ка|ну ка|можешь|ты можешь|не мог бы ты|будь добр|будь добра|" +
        "please|hey|ok|okay|could you|can you|would you|will you|por favor|porfa|oye|me puedes|puedes|podrias|me podrias|ok"
    private val politeAny = Regex(" (?:$POLITE)(?= )")

    internal fun norm(raw: String): String {
        var s = " " + fold(raw).replace("'", "").replace("%", " percent ") + " "
        s = s.replace(Regex("([ap])\\. ?m\\.?(?= |,)"), "$1m").replace(Regex("(\\d)([ap]m)(?= )"), "$1 $2")
            .replace(Regex("(\\d)[.](\\d\\d)(?!\\d)"), "$1:$2")
            .replace(Regex("(?<!\\d):|:(?!\\d)"), " ").replace(Regex("[^\\p{L}\\p{N}: ]"), " ").replace(Regex("\\s+"), " ")
        s = s.replace(politeAny, "")
        return digits(s.trim().split(' ').filter { it.isNotEmpty() })
    }

    private val ones = words("ноль нуль zero oh cero=0;один одну одна одной одного one uno=1;два две двух two dos=2;три трех three tres=3;четыре четырех four cuatro=4;" +
        "пять пяти five cinco=5;шесть шести six seis=6;семь семи seven siete=7;восемь восьми eight ocho=8;девять девяти nine nueve=9")
    private val teens = words("десять десяти ten diez=10;одиннадцать одиннадцати eleven once=11;двенадцать двенадцати twelve doce=12;тринадцать тринадцати thirteen trece=13;" +
        "четырнадцать четырнадцати fourteen catorce=14;пятнадцать пятнадцати fifteen quince=15;шестнадцать шестнадцати sixteen dieciseis=16;" +
        "семнадцать семнадцати seventeen diecisiete=17;восемнадцать восемнадцати eighteen dieciocho=18;девятнадцать девятнадцати nineteen diecinueve=19;" +
        "veintiuno veintiun veintiuna=21;veintidos=22;veintitres=23;veinticuatro=24;veinticinco=25;veintiseis=26;veintisiete=27;veintiocho=28;veintinueve=29")
    private val tens = words("двадцать двадцати twenty veinte=20;тридцать тридцати thirty treinta=30;сорок сорока forty cuarenta=40;пятьдесят пятидесяти fifty cincuenta=50;" +
        "шестьдесят sixty sesenta=60;семьдесят seventy setenta=70;восемьдесят eighty ochenta=80;девяносто ninety noventa=90")
    private val hundred = setOf("сто", "hundred", "cien", "ciento")
    private fun words(s: String) = s.split(';').flatMap { g -> g.substringBefore('=').split(' ').map { it to g.substringAfter('=').toInt() } }.toMap()

    /** «двадцать пять» → 25, «семь ноль пять» → 7 05, «шесть сорок» stays 6 40. */
    private fun digits(w: List<String>): String {
        val out = ArrayList<String>()
        var i = 0
        fun small(): Int? { // up to 99 from [i]
            val x = w.getOrNull(i) ?: return null
            tens[x]?.let { t ->
                i++
                val y = if (w.getOrNull(i) == "y") 1 else 0
                val u = w.getOrNull(i + y)?.let { ones[it] }?.takeIf { it > 0 }
                if (u != null) { i += y + 1; return t + u }
                return t
            }
            (teens[x] ?: ones[x])?.let { i++; return it }
            return null
        }
        while (i < w.size) {
            val x = w[i]
            if (x in hundred || (x == "one" || x == "a") && w.getOrNull(i + 1) == "hundred") {
                i += if (x in hundred) 1 else 2
                out += (100 + (small() ?: 0)).toString()
            } else if (ones[x] == 0 && w.getOrNull(i + 1)?.let { ones[it] } != null) { out += "0" + ones[w[i + 1]]; i += 2 }
            else out += small()?.toString() ?: run { i++; x }
        }
        return out.joinToString(" ")
    }

    // ---- a clock time ----

    private val ordinals = words("первого=1;второго=2;третьего=3;четвертого=4;пятого=5;шестого=6;седьмого=7;восьмого=8;девятого=9;десятого=10;одиннадцатого=11;двенадцатого=12")
    private fun back(h: Int) = if (h == 1) 12 else h - 1

    /** «половина восьмого», «quarter past eight», «cuarto para las ocho» → 7:30, 8:15, 7:45. */
    private fun spoken(line: String): String {
        var s = " $line "
        fun put(r: Regex, f: (MatchResult) -> String?) { s = r.replace(s) { m -> f(m)?.let { " $it " } ?: m.value } }
        val ord = ordinals.keys.joinToString("|")
        put(Regex(" (?:половин[ауе] |пол ?)($ord) ")) { "${back(ordinals.getValue(it.groupValues[1]))}:30" }
        put(Regex(" четверть ($ord) ")) { "${back(ordinals.getValue(it.groupValues[1]))}:15" }
        put(Regex(" без (четверти|\\d{1,2})(?: минут\\p{L}*)? (\\d{1,2}|час) ")) { to(it.groupValues[1], it.groupValues[2]) }
        put(Regex(" half past (\\d{1,2}) ")) { "${it.groupValues[1]}:30" }
        put(Regex(" (?:a )?(quarter|\\d{1,2})(?: minutes?)? (past|after|to|before|till) (\\d{1,2}) ")) { m ->
            val (n, w, h) = m.destructured
            if (w == "past" || w == "after") "$h:%02d".format(if (n == "quarter") 15 else n.toInt()) else to(n, h)
        }
        put(Regex(" (\\d{1,2}|la una) (?:y|con) (cuarto|media|\\d{1,2})(?: minutos)? ")) { m ->
            val n = when (val x = m.groupValues[2]) { "cuarto" -> 15; "media" -> 30; else -> x.toInt() }
            (if (m.groupValues[1] == "la una") "la 1" else m.groupValues[1]) + ":%02d".format(n)
        }
        put(Regex(" (\\d{1,2}|la una) menos (cuarto|\\d{1,2}) ")) { to(it.groupValues[2], it.groupValues[1]) }
        put(Regex(" (?:un )?(cuarto|\\d{1,2})(?: minutos)? para las? (\\d{1,2}|una) ")) { to(it.groupValues[1], it.groupValues[2]) }
        return s.replace(Regex("\\s+"), " ")
    }
    private fun to(n: String, h: String): String? {
        val m = n.toIntOrNull() ?: 15
        val hour = h.toIntOrNull() ?: 1
        return if (m in 1..59 && hour in 1..24) "${back(hour)}:%02d".format(60 - m) else null
    }

    private enum class Part { Am, Day, Night, Noon, Midnight }
    private val parts = listOf(
        " (?:утра|утром|in the morning|this morning|am|de la manana|por la manana|en la manana|de la madrugada) " to Part.Am,
        " (?:дня|днем|вечера|вечером|in the afternoon|in the evening|this evening|this afternoon|pm|de la tarde|por la tarde|en la tarde) " to Part.Day,
        " (?:ночи|ночью|at night|de la noche|por la noche|en la noche) " to Part.Night,
        " (?:в полдень|полдень|на полдень|at noon|noon|for noon|al mediodia|a mediodia|mediodia) " to Part.Noon,
        " (?:в полночь|полночь|на полночь|at midnight|midnight|for midnight|a medianoche|a la medianoche|medianoche) " to Part.Midnight,
    ).map { Regex(it.first) to it.second }

    private data class At(val time: LocalTime, val day: Int?, /** Morning or evening was said, or the hour leaves no doubt. */ val sure: Boolean)

    private const val PREP = "(?:в|на|к|at|for|by|to|a|las|la|para|de)"
    private val hourMinute = Regex("^(?:$PREP )*(?:(\\d{1,2})(?::(\\d\\d)| (\\d\\d)| (?:часов|часа|час)(?: (\\d{1,2})(?: минут\\p{L}*)?)?| oclock| horas)?|(час|una))(?: (?:ровно|sharp|en punto))?$")

    private fun clock(line: String): At? {
        var s = " " + spoken(line).trim() + " "
        var day: Int? = null
        fun day(r: String, d: Int): Boolean { val x = Regex(r).find(s) ?: return true; if (day != null) return false; day = d; s = s.replaceRange(x.range, " "); return true }
        s = s.replace(" tomorrow morning ", " tomorrow in the morning ").replace(" tomorrow evening ", " tomorrow in the evening ").replace(" tonight ", " today at night ")
        var part: Part? = null
        for ((r, p) in parts) r.find(s)?.let { if (part != null) return null; part = p; s = s.replaceRange(it.range, " ") }
        if (!day(" (?:на )?(?:завтра|tomorrow|manana) ", 1) || !day(" (?:на )?(?:сегодня|today|hoy) ", 0)) return null
        s = s.trim()
        if (part == Part.Noon || part == Part.Midnight)
            return if (Regex("(?:(?:$PREP|12)(?: |$))*").matches(s)) At(LocalTime.of(if (part == Part.Noon) 12 else 0, 0), day, true) else null
        val m = hourMinute.find(s) ?: return null
        val said = m.groupValues[1]
        val h = said.toIntOrNull() ?: 1
        val min = (m.groupValues[2] + m.groupValues[3] + m.groupValues[4]).ifEmpty { "0" }.toInt()
        if (h > 23 || min > 59) return null
        val hour = when (part) {
            Part.Am -> if (h == 12) 0 else h.takeIf { it < 12 }
            Part.Day -> if (h >= 12) h else h + 12
            Part.Night -> when (h) { 12 -> 0; in 0..4 -> h; in 5..11 -> h + 12; else -> h }
            else -> if (h in 1..4 && !said.startsWith("0")) null else h // three o'clock: at night or in the afternoon?
        } ?: return null
        return At(LocalTime.of(hour, min), day, part != null || h >= 12 || h == 0 || said.startsWith("0") || (day == 1 && h >= 7))
    }

    private const val SET = "поставь|поставить|установи|установить|заведи|завести|включи|включить|сделай|создай|запусти|запустить|начни|нужен|мне нужен|хочу|" +
        "set|set up|put|make|create|start|run|begin|add|give me|schedule|i need|i want|id like|" +
        "pon|ponme|poner|ponerme|me pones|programa|programame|programar|activa|activame|crea|configura|inicia|empieza|necesito|quiero|agrega|agregame|haz|hazme"
    private const val ART = "(?:мне |новый |еще один |an |a |the |my |new |another |una |un |la |el |otra |otro |nueva |me )*"

    private val alarms = listOf(
        "^(?:(?:$SET) )?${ART}(?:будильник|alarm(?: clock)?|alarma|despertador)(?: мне| for me| set)? (.+)$",
        "^(?:$SET) $ART(.+) (?:будильник|alarm)$", "^(.+) (?:$SET) $ART(?:будильник|alarma)$",
        "^(?:разбуди|разбудить|подними|поднять|буди)(?: меня| нас)? (.+)$", "^(.+) (?:разбуди|подними)(?: меня)?$",
        "^(?:мне |я )?(?:надо|нужно|хочу|должен|должна) (?:встать|вставать|проснуться|подняться|быть на ногах) (.+)$",
        "^(?:wake|get) me(?: up)? (.+)$", "^(?:i )?(?:need|have|want|got|gotta|must)(?: to)? (?:be up|wake up|get up|be awake) (.+)$",
        "^(?:despierta|levanta|despertar|levantar)me (.+)$", "^me (?:despiertas|levantas|despiertes|levantes) (.+)$",
        "^(?:tengo que|necesito|quiero|debo) (?:levantarme|despertarme|despertar|pararme|estar despierto|estar despierta) (.+)$",
    ).map(::Regex)

    private fun alarm(s: String): Command? {
        // The day may stand anywhere: «мне надо завтра встать в шесть».
        val tomorrow = Regex(" (?:завтра|tomorrow) ").find(" $s ")
        val line = if (tomorrow == null) s else " $s ".replaceRange(tomorrow.range, " ").trim() + tomorrow.value.trimEnd()
        for (x in setOf(s, line)) for (r in alarms) r.find(x)?.let { m -> clock(m.groupValues[1])?.let { return Command.Alarm(it.time, it.day) } }
        return null
    }

    // ---- a length of time ----

    private const val H = "(?:часов|часа|час|hours?|horas?)"
    private const val M = "(?:минуточек|минутку|минуты|минуту|минута|минут|мин|minutes?|mins?|minutos?|minutitos?)"
    private const val S = "(?:секунды|секунду|секунда|секунд|сек|seconds?|secs?|segundos?)"
    private val halves = listOf(
        "полчаса|полчасика|(?:a )?half an? hour|(?:a )?half hour|media hora|media horita" to "30 минут", "полминуты|half a minute|medio minuto" to "30 секунд",
        "(?:a )?quarter of an hour|четверть часа|(?:un )?cuarto de hora" to "15 минут", "полтора часа|(?:an|1) hour and a half|(?:una |1 )?hora y media" to "90 минут",
        "полторы минуты|(?:a|1) minute and a half|(?:un |1 )?minuto y medio" to "90 секунд", "three quarters of an hour|tres cuartos de hora|3 cuartos de hora" to "45 минут",
    ).map { Regex(" (?:${it.first})(?= )") to " " + it.second }
    private val half = Regex(" (\\d{1,2})(?: (?:and a half|с половиной) ($H|$M)| ($H|$M) (?:and a half|с половиной|y medi[ao]))(?= )")
    private val lead = Regex("^(?:(?:на|for|of|de|por|para|with|con) )?")
    private val piece = Regex("^(?:(?:и|and|y|con) )?(?:(\\d{1,4}) |(?:an?|una?) )?(?:($H)|($M)|($S))(?: |$)")

    /** Seconds, or null unless the whole line is a length of time. */
    private fun length(line: String): Int? {
        var s = " $line "
        halves.forEach { (r, to) -> s = s.replace(r, to) }
        s = half.replace(s) { m -> val n = m.groupValues[1].toInt(); val u = m.groupValues[2] + m.groupValues[3]
            if (Regex(H).matches(u)) " ${n * 60 + 30} минут" else " ${n * 60 + 30} секунд" }.trim().replace(lead, "")
        var sum = 0L; var last = 4
        while (s.isNotEmpty()) {
            val m = piece.find(s) ?: return null
            val n = m.groupValues[1].toLongOrNull() ?: 1
            val rank = when { m.groupValues[2].isNotEmpty() -> 3; m.groupValues[3].isNotEmpty() -> 2; else -> 1 }
            if (rank >= last) return null // hours, then minutes, then seconds, each once
            last = rank
            sum += n * when (rank) { 3 -> 3600; 2 -> 60; else -> 1 }
            s = s.substring(m.range.last + 1).trim()
        }
        return sum.toInt().takeIf { sum in 1..86_400 }
    }

    private val timers = listOf(
        "^(?:(?:$SET) )?${ART}(?:таймер|обратный отсчет|timer|countdown|temporizador|cronometro|cuenta atras|cuenta regresiva|conteo regresivo)(?: мне| set)? (.+)$",
        "^(?:(?:$SET) )?$ART(.+) (?:таймер|timer|countdown)$", "^(?:$SET) (.+) (?:en el|de|al) (?:temporizador|timer|cronometro)$",
        "^(?:засеки|засечь|отсчитай|отсчитать)(?: мне)? (.+)$", "^(?:count ?down|time)(?: me)?(?: from)? (.+)$", "^(?:cuenta|cuentame|mide|midame) (.+)$",
    ).map(::Regex)

    private fun timer(s: String): Command? {
        for (r in timers) r.find(s)?.let { m -> length(m.groupValues[1])?.let { return Command.Timer(it) } }
        return null
    }

    // ---- a reminder: a time and the person's own words, in either order ----

    private val reminder = Regex("^(?:(?:$POLITE)[, ]+)*(?:напомни|напомнить|напомните|remind|recuerda|avisa|recordar)(?: мне| me|me)?[,:]? +(.+)$")
    private val politeEnd = Regex("[, ]+(?:$POLITE)$")
    private val inTime = Regex("^(?:через|спустя|in|after|en|dentro de) (.+)$")
    private val intro = Regex("^(?:,|о том|про то|что|чтобы|мне|to|that|about|i need to|i have to|que|de que|de|para|tengo que|me toca) +")
    /** Words of a time left in the text: said some way not understood here. */
    private val timeLeft = Regex(" (?:завтра|послезавтра|сегодня|через|кажд\\p{L}+|утра|утром|вечера|вечером|днем|ночью|понедельник|вторник|сред[уа]|четверг|пятниц[уа]|суббот[уа]|воскресенье|" +
        "tomorrow|today|tonight|every|morning|evening|afternoon|noon|(?:mon|tues|wednes|thurs|fri|satur|sun)days?|manana|hoy|cada|tarde|noche|lunes|martes|miercoles|jueves|viernes|sabado|domingo|" +
        "(?:в|к|at|by|a las|in|en) \\d[\\d:]*) ")
    private const val DEVICE = "поставь|включи|выключи|напомни|разбуди|засеки|установи|удали|найди|переведи|set|turn|remind me|wake|play|delete|find|translate|pon|ponme|enciende|prende|apaga|despiertame|recuerdame|avisame|busca|traduce|borra"
    /** A second command in the same breath. */
    private val second = Regex(" (?:и|а|потом|затем|and|then|also|y|luego|despues|tambien) (?:(?:потом|затем|еще|then|also|luego|despues) )*(?:$DEVICE) ")

    private fun remind(raw: String): Command? {
        val folded = fold(raw).replace(politeEnd, "")
        val m = reminder.find(folded) ?: return null
        val w = raw.substring(m.groups[1]!!.range).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (w.size > 40) return null
        fun whole(x: List<String>) = norm(x.joinToString(" "))
        fun make(time: List<String>, text: List<String>): Command? {
            val line = whole(time)
            val words = own(text.joinToString(" "))
            if (words.isNotEmpty() && (timeLeft.containsMatchIn(" ${whole(text)} ") || second.containsMatchIn(" ${whole(text)} "))) return null
            inTime.find(line)?.let { x ->
                val sec = length(x.groupValues[1])
                if (sec != null) return if (words.isEmpty()) Command.Timer(sec) else if (sec % 60 == 0) Command.Remind(words, minutes = sec / 60) else null
            }
            if (words.isEmpty() || !Regex("^(?:завтра|сегодня|в|к|at|tomorrow|today|tonight|a|al|manana|hoy|by) .*").matches("$line ")) return null
            return clock(line)?.takeIf { it.sure }?.let { Command.Remind(words, time = it.time, day = it.day) }
        }
        for (i in w.size downTo 1) make(w.subList(0, i), w.subList(i, w.size))?.let { return it }
        for (i in 1 until w.size) make(w.subList(i, w.size), w.subList(0, i))?.let { return it }
        return null
    }

    /** The person's words without «that» and «to» in front. */
    private fun own(s: String): String {
        var x = s.trim().trim(*EDGE, ':', '-', '—')
        while (true) { val m = intro.find(fold(x)) ?: break; x = x.substring(m.range.last + 1).trim() }
        return x
    }

    // ---- a note ----

    private val notes = listOf(
        "запиши(?:те)?(?: мне| себе)?(?:,? (?:в (?:заметки|блокнот)|заметку|новую заметку))?", "(?:добавь|внеси|сохрани|занеси)(?: мне)? в (?:заметки|блокнот)",
        "(?:сделай|создай|добавь|оставь|сохрани)(?: мне)?(?: новую)? заметку", "(?:новая )?заметка",
        "(?:take|make|add|create|save|leave)(?: me)?(?: a)?(?: quick| new)? note", "new note", "note(?: down| to self)?", "(?:write|jot)(?: this| it)? down", "add to (?:my |the )?notes",
        "(?:apunta|anota)(?:me)?(?: en (?:mis |las )?notas)?", "(?:haz|crea|agrega|toma|escribe|guarda|deja|anade)(?:me)?(?: una)?(?: nueva)? nota", "nueva nota", "nota", "(?:agrega|anade|pon|guarda) (?:a|en) (?:mis |las )?notas",
    ).joinToString("|").let { Regex("^(?:(?:$POLITE)[, ]+)*(?:$it)(?: saying| that says| que diga)?(?:[:,. ]+)(.+)$", RegexOption.DOT_MATCHES_ALL) }
    private val noteTail = Regex("^(?:(?:$POLITE)[, ]+)*(?:add|put|save|agrega|anade|pon|guarda|добавь|внеси) (.+) (?:to|in|a|en|в) (?:my |the |mis |las |мои )?(?:notes|notas|заметки)$")
    /** Not words to write down: a recording, something said before, an older note. */
    private val notText = Regex("^(?:звук|разговор|аудио|голос|голосов\\p{L}+|видео|радио|эфир|меня|нас|это|этот|эту|подкаст|лекци\\p{L}+|встречу|интервью|совещани\\p{L}+|музыку|песню|станци\\p{L}+|из|от|с|за|на диктофон|то|все|последн\\p{L}+|" +
        "this|it|these|everything|what|from|with|on|last|audio|the (?:radio|audio|conversation|meeting|last)|esto|eso|todo|lo|del|audio|la (?:radio|conversacion|reunion|ultima)|el (?:audio|podcast)|hacia|a) ")

    private fun note(raw: String): Command? {
        val f = fold(raw)
        val m = notes.find(f) ?: noteTail.find(f) ?: return null
        val said = f.substring(0, m.groups[1]!!.range.first)
        var text = raw.substring(m.groups[1]!!.range)
        politeEnd.find(fold(text))?.let { text = text.substring(0, it.range.first) }
        text = text.trim().trim(' ', ',', ':', '"', '«', '»')
        val x = fold(text)
        // «note about the milk», «заметка про отпуск»: an old one is asked for, unless a new one was ordered.
        if (Regex("^(?:note|nota|заметка) $").matches(said) && Regex("^(?:about|про|о|об|sobre|de) .*").matches(x)) return null
        Regex("^(?:о том,? что|что|to|that|of|que|de que) +").find(x)?.let { text = text.substring(it.range.last + 1) }
        val line = " " + fold(text).replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim() + " "
        if (line.isBlank() || notText.containsMatchIn(line.trimStart()) || second.containsMatchIn(line) || Regex(" (?:диктофон|запись|радио|recording) ").containsMatchIn(line)) return null
        return Command.Note(text.replaceFirstChar { it.uppercase() })
    }

    // ---- the player and its volume ----

    private const val PCT = "(?: процент\\p{L}*| percent| por ciento| porciento)?"
    private const val BIT = "(?:чуть чуть |чуть |немного |еще |a little bit |a little |a bit |much |un poco |un poquito |poquito |mucho )*"
    private const val AFTER = "(?: чуть чуть| чуть| немного| a little bit| a little| a bit| some more| more| un poco| un poquito| poquito| mas| tantito)*"
    private const val SOUND = "(?:громкость|громкости|звук|звука|volume|sound|volumen|sonido)"
    private const val PLAYS = "(?:радио|музыку|подкаст|песню|звук|radio|music|podcast|song|sound|musica|cancion|sonido)"

    private val radio = listOf(
        "(?:включи|включить|вруби|запусти|поставь|заведи|послушаем|послушать)(?: мне| нам)?(?: какую нибудь| какое нибудь| любую| любое)? (?:радио|радиостанцию|станцию)", "радио(?: включи)?", "(?:я )?хочу (?:послушать |слушать )?радио",
        "(?:turn|switch|put) on (?:the |some |my )?radio", "(?:turn|switch|put) (?:the |some |my )?radio on", "(?:play|start|resume)(?: me)?(?: the| some| any| a| my)? radio(?: station)?",
        "(?:i (?:want|wanna|would like|feel like)|id like|lets|let me)(?: to)? (?:listen to|hear|listening to)(?: the| some)? radio", "radio(?: on)?",
        "(?:pon|ponme|poner|enciende|prende|prendeme|encender|activa|toca|quiero)(?: la| el| un poco de| alguna| una| algo de)? (?:radio|emisora(?: de radio)?|estacion(?: de radio)?)",
        "(?:quiero|me gustaria|quisiera|vamos a)(?: escuchar| oir)(?: un poco de| la| el| algo de)? radio",
    ).whole()
    private val stop = listOf(
        "(?:выключи|выключить|останови|остановить|выруби|вырубай|прекрати|заглуши|отключи|хватит|стоп|поставь на паузу)(?: всю| эту| это)? (?:радио|музыку|музыки|подкаст|песню|воспроизведение|станцию)", "(?:поставь )?(?:радио|музыку|подкаст) на паузу",
        "(?:stop|pause|turn off|switch off|shut off|kill|cut)(?: playing)?(?: the| this| that| my)? (?:radio|music|podcast|song|playback|station)", "(?:turn|switch|shut)(?: the| this| that| my)? (?:radio|music|podcast) off",
        "(?:apaga|apagar|apagame|para|deten|pausa|quita|corta|detener)(?: ya)?(?: la| el| esta| este)? (?:radio|musica|podcast|cancion|reproduccion|estacion)",
    ).whole()
    private val stopBare = listOf("стоп|хватит|хватит играть|пауза|на паузу|поставь на паузу|перестань играть|остановись", "(?:thats enough )?(?:stop|pause|stop playing|stop it|pause it|enough)|thats enough", "para|pausa|alto|basta|ya basta|deja de sonar|deja de tocar|detente|(?:ya )?parale").whole()
    private val up = listOf(
        "(?:сделай )?${BIT}(?:по)?громче(?: $PLAYS)?", "(?:сделай )?$PLAYS $BIT(?:по)?громче", "(?:прибавь|прибавить|увеличь|добавь|подними) $BIT$SOUND",
        "(?:make it |play it )?$BIT(?:louder|higher)", "(?:turn|crank|bump) (?:it|that|(?:the )?(?:volume|sound|radio|music)) up$AFTER", "turn up (?:the )?(?:volume|sound|radio|music)$AFTER", "(?:volume|sound) up$AFTER", "(?:increase|raise) (?:the )?$SOUND$AFTER",
        "(?:sube|subir|aumenta|subeme|subele)$AFTER(?: al| el| la| a la) (?:volumen|sonido|musica|radio)$AFTER", "subele$AFTER", "(?:pon(?:lo|la) |suena )?${BIT}mas (?:alto|fuerte|volumen)",
    ).whole()
    private val down = listOf(
        "(?:сделай )?$BIT(?:по)?тише(?: $PLAYS)?", "(?:сделай )?$PLAYS $BIT(?:по)?тише", "(?:убавь|убавить|уменьши|снизь|приглуши|сбавь) $BIT(?:$SOUND|радио|музыку)",
        "(?:make it |play it )?$BIT(?:quieter|softer|lower)", "turn (?:it|that|(?:the )?(?:volume|sound|radio|music)) down$AFTER", "turn down (?:the )?(?:volume|sound|radio|music)$AFTER", "(?:volume|sound) down$AFTER", "(?:decrease|reduce|lower) (?:the )?$SOUND$AFTER",
        "(?:baja|bajar|reduce|disminuye|bajame|bajale)$AFTER(?: al| el| la| a la) (?:volumen|sonido|musica|radio)$AFTER", "bajale$AFTER", "(?:pon(?:lo|la) )?$BIT(?:mas (?:bajo|bajito|quedito)|menos volumen)",
    ).whole()
    private val level = Regex("^(?:(?:поставь|сделай|установи|set|put|change|make|pon|ponme|ponle|ajusta|deja) )?(?:the |el )?$SOUND(?: на| to| at| al| a| en)? (?:the |la |el )?(\\d{1,3}|максимум|полную|минимум|половину|max|maximum|full|minimum|half|maximo|minimo|mitad)$PCT$")
    private val levelTo = Regex("^(?:прибавь|увеличь|убавь|уменьши|снизь|подними|turn|raise|lower|sube|baja|bring) (?:the |el )?$SOUND (?:до|up to|down to|to|al|a|hasta(?: el)?) (\\d{1,3})$PCT$")

    private fun List<String>.whole() = Regex("^(?:${joinToString("|")})$")

    private fun player(s: String): Command? {
        (level.find(s) ?: levelTo.find(s))?.let { m ->
            val v = when (val x = m.groupValues[1]) { "максимум", "полную", "max", "maximum", "full", "maximo" -> 100; "половину", "half", "mitad" -> 50; "минимум", "minimum", "minimo" -> 10; else -> x.toInt() }
            return if (v in 0..100) Command.Volume(to = v) else null
        }
        return when {
            up.matches(s) -> Command.Volume(by = STEP)
            down.matches(s) -> Command.Volume(by = -STEP)
            radio.matches(s) -> Command.Radio
            stop.matches(s) -> Command.Stop(bare = false)
            stopBare.matches(s) -> Command.Stop(bare = true)
            else -> null
        }
    }

    // ---- the time ----

    private const val TELL = "(?:скажи |подскажи |а |скажи мне |tell me |do you know |dime |me dices |sabes )?"
    private val time = listOf(
        "$TELL(?:который (?:сейчас )?час|сколько (?:сейчас |там |уже )?времени|сколько (?:сейчас )?время|(?:точное |текущее )?время)(?: сейчас)?",
        "$TELL(?:what time is it|what time it is|whats the (?:current )?time|what is the (?:current )?time|the time|the current time)(?: now| right now)?", "do you have the time|current time",
        "$TELL(?:que hora es|que horas son|que hora tienes|que hora tenemos|la hora)(?: ahora| ahorita| ya)?",
    ).whole()
    private val date = listOf(
        "$TELL(?:сегодня )?(?:какое|какой|какая) (?:сейчас |у нас )?(?:сегодня )?(?:у нас )?(?:число|день недели|день|дата)(?: сегодня)?(?: недели)?", "$TELL(?:сегодняшнее число|сегодняшняя дата)",
        "$TELL(?:what day is (?:it|today)|what day it is|what date is it|(?:whats|what is) (?:the date|todays date|the day|the date today)|todays date|the date|what day of the week is it)(?: today)?",
        "$TELL(?:que (?:fecha|dia) (?:es|estamos|tenemos)|que dia de la semana es|a que (?:dia |fecha )?estamos|a cuanto estamos|a como estamos|la fecha(?: de)?)(?: hoy)?",
    ).whole()

    private fun clockAsked(s: String): Command? = if (time.matches(s)) Command.Clock(false) else if (date.matches(s)) Command.Clock(true) else null
}
