package com.liveratti.digausted

import com.liveratti.digausted.recording.Place
import com.liveratti.digausted.recording.PlaceLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files
import java.time.ZoneId

/**
 * Where the recording was, as the user asked to be handed it (2026-12-02): its own file,
 * `hora,lat,lon`, one line per fix, which goes beside the audio with no text in it.
 */
class PlacesTest {
    private val zone = ZoneId.of("America/Mexico_City")
    private val t0 = 1_764_547_500_000L // 2025-11-30 18:05 in Mexico City

    private fun log() = PlaceLog(Files.createTempDirectory("places").toFile()) { zone }

    @Test
    fun `a day is the header the user asked for and one line per fix`() {
        val log = log()
        log.add(Place(t0, 20.5888, -100.3899, 12f))
        log.add(Place(t0 + 60_000, 20.6123, -100.4012, 30f))
        val lines = log.csv("2025-11-30")!!.trim().lines()
        assertEquals(PlaceLog.CSV_HEADER, lines[0])
        assertEquals("18:05,20.588800,-100.389900", lines[1])
        assertEquals("18:06,20.612300,-100.401200", lines[2])
        assertEquals(3, lines.size)
        assertNull("a day with no fix has no file", log.csv("2025-11-29"))
        assertEquals(listOf("2025-11-30"), log.days())
        assertEquals(t0 + 60_000, log.lastFixMs())
    }

    @Test
    fun `a piece of a day carries the fixes around it, not the whole day`() {
        val log = log()
        log.add(Place(t0, 20.5888, -100.3899, 12f))
        log.add(Place(t0 + 3 * 3_600_000, 20.6123, -100.4012, 30f))
        val lines = log.csvBetween(t0 + 60_000, t0 + 2 * 60_000)!!.trim().lines()
        assertEquals(listOf(PlaceLog.CSV_HEADER, "18:05,20.588800,-100.389900"), lines)
        assertEquals(2, log.csvBetween(t0, t0 + 3 * 3_600_000)!!.trim().lines().size - 1)
    }

    @Test
    fun `the same fix twice is one line, and a deleted day leaves nothing behind`() {
        val log = log()
        log.add(Place(t0, 20.5888, -100.3899, 12f))
        log.add(Place(t0, 20.5888, -100.3899, 12f))
        assertEquals(2, log.csv("2025-11-30")!!.trim().lines().size)
        log.deleteDay("2025-11-30")
        assertNull(log.csv("2025-11-30"))
        assertEquals(emptyList<String>(), log.days())
    }
}
