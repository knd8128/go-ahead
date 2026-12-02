package com.liveratti.digausted

import com.liveratti.digausted.transcription.TimeWindow
import com.liveratti.digausted.transcription.TimeWindows
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The hours of the day as a filter that means the same on every day (asked for on 2026-12-01):
 * «Work» 8:00–17:00 must catch the morning of any day, and a window that crosses midnight must
 * catch both halves of the night.
 */
class WindowsTest {
    private val zone = ZoneId.of("America/Mexico_City")

    /** 2026-11-30 (Monday) at [hour]:[minute] in Mexico City. */
    private fun at(hour: Int, minute: Int = 0, day: Int = 30): Long =
        java.time.LocalDate.of(2026, 11, day).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private val work = TimeWindow("Work", 8 * 60, 17 * 60)
    private val night = TimeWindow("Night", 22 * 60, 2 * 60)

    @Test
    fun `an hour inside the window is covered, on any day`() {
        assertTrue(work.covers(at(8, 0), zone))
        assertTrue(work.covers(at(12, 30), zone))
        assertTrue(work.covers(at(9, 0, day = 12), zone))
        assertFalse(work.covers(at(7, 59), zone))
        assertFalse(work.covers(at(17, 0), zone))
        assertFalse(work.covers(at(23, 0), zone))
    }

    @Test
    fun `a window that crosses midnight holds both halves of the night`() {
        assertTrue(night.wraps)
        assertTrue(night.covers(at(22, 30), zone))
        assertTrue(night.covers(at(1, 30), zone))
        assertFalse(night.covers(at(3, 0), zone))
        assertFalse(night.covers(at(12, 0), zone))
    }

    @Test
    fun `a conversation that only touches the window is let through`() {
        assertTrue(work.overlaps(at(7, 30), at(8, 30), zone))
        assertTrue(work.overlaps(at(16, 50), at(18, 0), zone))
        assertTrue(work.overlaps(at(6, 0), at(23, 0), zone))
        assertFalse(work.overlaps(at(18, 0), at(19, 0), zone))
        assertFalse(work.overlaps(at(5, 0), at(7, 0), zone))
    }

    @Test
    fun `a conversation across midnight is let through by a night window`() {
        // 23:30 on 30 November to 00:30 on 1 December: one conversation, two calendar days.
        assertTrue(night.overlaps(at(23, 30), at(23, 30) + 60 * 60_000, zone))
        assertTrue(night.overlaps(at(23, 30), at(23, 50), zone))
        // 03:30 to 04:00 is after the window closed at 02:00.
        assertFalse(night.overlaps(at(3, 30), at(4, 0), zone))
        // The small hours of the morning belong to the night that started the day before.
        assertTrue(night.overlaps(at(0, 30), at(1, 0), zone))
    }

    @Test
    fun `an empty range is the instant it starts at`() {
        assertTrue(work.overlaps(at(9, 0), at(9, 0), zone))
        assertFalse(work.overlaps(at(19, 0), at(19, 0), zone))
    }

    @Test
    fun `the label is the clock, to the minute`() {
        assertEquals("08:00 – 17:00", work.label())
        assertEquals("22:00 – 02:00", night.label())
    }

    @Test
    fun `what is kept survives a round trip, and nonsense is dropped`() {
        val kept = listOf(work, night)
        val back = TimeWindows.parse(org.json.JSONArray().apply { kept.forEach { put(it.json()) } }.toString())
        assertEquals(kept, back)
        assertEquals(emptyList<TimeWindow>(), TimeWindows.parse("not json"))
        assertEquals(emptyList<TimeWindow>(), TimeWindows.parse("""[{"n":"","f":1,"t":2}]"""))
        assertEquals(emptyList<TimeWindow>(), TimeWindows.parse("""[{"n":"x","f":-1,"t":2}]"""))
        assertEquals(emptyList<TimeWindow>(), TimeWindows.parse("""[{"n":"x","f":0,"t":1440}]"""))
    }

    @Test
    fun `no more windows are kept than the screen offers`() {
        val many = (1..9).map { TimeWindow("w$it", it * 60, it * 60 + 30) }
        val back = TimeWindows.parse(org.json.JSONArray().apply { many.forEach { put(it.json()) } }.toString())
        assertEquals(TimeWindow.MAX, back.size)
    }
}
