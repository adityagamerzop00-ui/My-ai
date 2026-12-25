package com.localagent.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ScheduleTimeParserTest {
    // Fixed "now": 2026-12-23 10:00 local.
    private val now: Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 23, 10, 0, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun at(dayOffset: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance().apply {
        timeInMillis = now
        add(Calendar.DAY_OF_YEAR, dayOffset)
        set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test fun kalSubahBaje() {
        val p = ScheduleTimeParser.parse("kal subah 8 baje whatsapp kholo", now)!!
        assertEquals(at(1, 8), p.atMillis)
        assertEquals("whatsapp kholo", p.command)
    }

    @Test fun tomorrowAtAm() {
        val p = ScheduleTimeParser.parse("tomorrow at 8 am call mom", now)!!
        assertEquals(at(1, 8), p.atMillis)
        assertEquals("call mom", p.command)
    }

    @Test fun inFiveMinutes() {
        val p = ScheduleTimeParser.parse("in 5 minutes open maps", now)!!
        assertEquals(now + 5 * 60_000L, p.atMillis)
        assertEquals("open maps", p.command)
    }

    @Test fun baadRelative() {
        val p = ScheduleTimeParser.parse("5 minute baad music chalao", now)!!
        assertEquals(now + 5 * 60_000L, p.atMillis)
        assertEquals("music chalao", p.command)
    }

    @Test fun parsoDopharDefaultHour() {
        val p = ScheduleTimeParser.parse("parso dopahar ko capcut kholo", now)!!
        assertEquals(at(2, 13), p.atMillis)
        assertEquals("capcut kholo", p.command)
    }

    @Test fun bareClockPastRollsToTomorrow() {
        val p = ScheduleTimeParser.parse("8 baje cricket dekho", now)!!
        assertEquals(at(1, 8), p.atMillis)
        assertEquals("cricket dekho", p.command)
    }

    @Test fun shaamEvening() {
        val p = ScheduleTimeParser.parse("shaam 6 baje dost ko call karo", now)!!
        assertEquals(at(0, 18), p.atMillis)
        assertEquals("dost ko call karo", p.command)
    }

    @Test fun colonTime() {
        val p = ScheduleTimeParser.parse("aaj 16:30 meeting ki tayari karo", now)!!
        assertEquals(at(0, 16, 30), p.atMillis)
        assertEquals("meeting ki tayari karo", p.command)
    }

    @Test fun noTimeNoSchedule() {
        assertNull(ScheduleTimeParser.parse("whatsapp kholo", now))
        assertNull(ScheduleTimeParser.parse("timer 5 minute", now))
        assertNull(ScheduleTimeParser.parse("open youtube and play a song", now))
    }

    @Test fun alarmPhrasesAreLeftToAlarmRule() {
        assertNull(ScheduleTimeParser.parse("aaj shaam ko 5 baje alarm lagao", now))
        assertNull(ScheduleTimeParser.parse("kal 7 baje alarm bajana", now))
    }

    @Test fun dayOnlyDefaultsTo8am() {
        val p = ScheduleTimeParser.parse("kal phone charge pe lagao", now)!!
        assertEquals(at(1, 8), p.atMillis)
        assertEquals("phone charge pe lagao", p.command)
    }

    @Test fun devanagariKalSubah() {
        val p = ScheduleTimeParser.parse("कल सुबह 8 बजे व्हाट्सएप खोलो", now)
        assertNotNull(p)
        assertEquals(at(1, 8), p!!.atMillis)
        assertTrue(p.command.contains("व्हाट्सएप"))
    }
}
