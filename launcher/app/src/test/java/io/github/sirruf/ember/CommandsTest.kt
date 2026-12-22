package io.github.sirruf.ember

import io.github.sirruf.ember.tools.Command
import io.github.sirruf.ember.tools.Commands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime

/** Phrases in three languages (resources/commands): `lang|phrase|action|value`, «server» — must not be run here. */
class CommandsTest {
    private class Score(val right: Int, val toServer: List<String>, val wrong: List<String>, val commands: Int)

    private fun right(c: Command, action: String, v: String): Boolean = when (c) {
        is Command.Alarm -> action == "alarm" && c.time == LocalTime.parse(v)
        is Command.Timer -> action == "timer" && c.seconds == v.toInt()
        is Command.Remind -> action == "reminder" && v.substringAfter(';').lowercase() in c.text.lowercase() &&
            v.substringBefore(';').let { w -> if (w.startsWith("+")) c.minutes == w.drop(1).toInt() else c.time == LocalTime.parse(w) }
        is Command.Note -> action == "note" && v.lowercase() in c.text.lowercase()
        Command.Radio -> action == "radio"
        is Command.Stop -> action == "stop"
        is Command.Volume -> action == "volume" && when (v) { "up" -> c.by > 0; "down" -> c.by < 0; else -> c.to == v.toInt() }
        is Command.Clock -> action == "time"
    }

    private fun score(file: String): Score {
        val lines = javaClass.getResource("/commands/$file")!!.readText().lines().filter { it.isNotBlank() }
        var ok = 0; var commands = 0
        val missed = mutableListOf<String>(); val wrong = mutableListOf<String>()
        for (l in lines) {
            val (_, phrase, action, v) = l.split('|')
            val c = Commands.parse(phrase)
            if (action != "server") commands++
            when {
                c == null -> if (action == "server") Unit else missed += l
                action != "server" && right(c, action, v) -> ok++
                else -> wrong += "$l -> $c"
            }
        }
        println("$file: commands understood $ok of $commands, to the server ${missed.size}, wrong ${wrong.size}")
        if (file != "final.txt") { missed.forEach { println("  - $it") }; wrong.forEach { println("  ! $it") } }
        return Score(ok, missed, wrong, commands)
    }

    @Test fun `the phrases of the first trial`() = score("known.txt").let { assertEquals(emptyList<String>(), it.wrong); assertTrue(it.right >= it.commands * 0.97) }
    @Test fun `phrases by somebody who had not seen the rules`() = score("dev.txt").let { assertEquals(emptyList<String>(), it.wrong); assertTrue(it.right >= it.commands * 0.9) }
    @Test fun `phrases kept aside while the rules were written`() = score("final.txt").let { assertEquals(emptyList<String>(), it.wrong); assertTrue(it.right >= it.commands * 0.85) }

    @Test fun `what is said in two ways goes to the server`() = listOf("разбуди в три", "alarm at 4", "напомни в 7 позвонить маме", "не ставь будильник на 7", "поставь будильник на 7 и включи радио",
        "поставь будильник на понедельник на 8", "отмени будильник на 7", "прибавь громкость на 10", "громкость 140", "включи радио джаз", "запиши", "запиши разговор", "запиши это", "таймер", "таймер на 30 часов", "")
        .forEach { assertNull(it, Commands.parse(it)) }

    @Test fun `times as people say them`() = mapOf("разбуди в половине восьмого" to "07:30", "будильник без пятнадцати семь" to "06:45", "разбуди в семь ноль пять" to "07:05", "будильник на 3 часа ночи" to "03:00",
        "будильник на час дня" to "13:00", "разбуди в двенадцать ночи" to "00:00", "wake me at a quarter to seven" to "06:45", "alarm for 7 p.m." to "19:00", "set an alarm for noon" to "12:00", "pon la alarma a las siete menos cuarto" to "06:45",
        "despiértame a cuarto para las ocho" to "07:45", "будильник на 19:20" to "19:20").forEach { (p, t) -> assertEquals(p, LocalTime.parse(t), (Commands.parse(p) as? Command.Alarm)?.time) }

    @Test fun `the person's own words stay as they were said`() {
        assertEquals(Command.Note("Код от подъезда 45, квартира 7"), Commands.parse("Запиши: код от подъезда 45, квартира 7."))
        assertEquals(Command.Remind("Позвонить Ёлке", minutes = 90), Commands.parse("Напомни через полтора часа Позвонить Ёлке"))
        assertEquals(Command.Remind("забрать посылку", time = LocalTime.of(9, 0), day = 1), Commands.parse("напомни завтра в 9 утра забрать посылку"))
        assertEquals(Command.Remind("забрать посылку", time = LocalTime.of(19, 30)), Commands.parse("напомни забрать посылку в 7:30 вечера"))
    }

    @Test fun `an alarm for a day it would miss is not set here`() {
        val morning = LocalDateTime.of(2026, 12, 21, 6, 0); val evening = LocalDateTime.of(2026, 12, 21, 23, 0)
        val tomorrow = Commands.parse("разбуди завтра в семь") as Command.Alarm
        assertFalse(Commands.fits(tomorrow, morning)); assertTrue(Commands.fits(tomorrow, evening))
        assertFalse(Commands.fits(Commands.parse("разбуди сегодня в семь утра") as Command.Alarm, evening))
        assertTrue(Commands.fits(Commands.parse("разбуди в семь") as Command.Alarm, evening))
    }
}
