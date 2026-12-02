package com.liveratti.digausted

import com.liveratti.digausted.pendant.ChunkCutter
import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.recording.Place
import com.liveratti.digausted.recording.PlaceLog
import com.liveratti.digausted.recording.Purge
import com.liveratti.digausted.transcription.Segment
import com.liveratti.digausted.transcription.TranscriptStore
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the record weighs, and letting go of part of it by date (asked for on 2026-12-01). ADR
 * 0003 is unchanged: only these calls delete, and only the dates the user named.
 */
class StorageTest {
    private val utc = ZoneId.of("UTC")
    private fun tmp(): File = Files.createTempDirectory("digausted-storage").toFile().apply { deleteOnExit() }

    /** 2026-11-30 10:00:00 UTC. */
    private val t0 = 1_796_032_800_000L
    private val day = 24 * 3_600_000L

    private fun celt20(): ByteArray = ByteArray(40).also { it[0] = (31 shl 3).toByte() }

    /** A store with one 30 s chunk on each of the days ending at 2026-11-30, going back. */
    private fun store(vararg daysBack: Int): AudioStore = AudioStore(tmp()) { utc }.apply {
        for (d in daysBack) assertTrue(file(ChunkCutter.Chunk((t0 - d * day) / 1000.0, List(1500) { celt20() })))
    }

    @Test
    fun `what is on the phone is the span of the days and what they weigh`() {
        val audio = store(0, 1, 40)
        val onDisk = Purge.onDisk(audio)
        assertEquals(3, onDisk.days)
        assertEquals("2026-10-21", onDisk.oldest)
        assertEquals("2026-11-30", onDisk.newest)
        assertTrue(onDisk.bytes > 0)
    }

    @Test
    fun `older than a month is the days before that date, and nothing else`() {
        val days = store(0, 1, 40, 100).days()
        val older = Purge.before(days, LocalDate.of(2026, 11, 1))
        assertEquals(listOf("2026-08-22", "2026-10-21"), older)
    }

    @Test
    fun `a range takes both of its ends, whichever way round they are given`() {
        val days = store(0, 1, 2, 40).days()
        assertEquals(listOf("2026-11-28", "2026-11-29", "2026-11-30"), Purge.between(days, LocalDate.of(2026, 11, 28), LocalDate.of(2026, 11, 30)))
        assertEquals(listOf("2026-11-28", "2026-11-29", "2026-11-30"), Purge.between(days, LocalDate.of(2026, 11, 30), LocalDate.of(2026, 11, 28)))
        assertEquals(emptyList<String>(), Purge.between(days, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31)))
    }

    @Test
    fun `a day goes with its transcript, and the rest is untouched`() {
        val audio = store(0, 1, 2)
        val transcripts = TranscriptStore(tmp())
        transcripts.append("2026-11-28", Segment(t0 - 2 * day, t0 - 2 * day + 1_000, "gone"))
        transcripts.append("2026-11-30", Segment(t0, t0 + 1_000, "kept"))
        val weighed = Purge.weigh(Purge.before(audio.days(), LocalDate.of(2026, 11, 29)), audio)
        assertEquals(listOf("2026-11-28"), weighed.days)
        assertTrue(weighed.bytes > 0)

        val taken = Purge.delete(weighed.days, audio, transcripts)
        assertEquals(weighed.bytes, taken.bytes)
        assertEquals(listOf("2026-11-30", "2026-11-29"), audio.days())
        assertEquals(emptyList<Segment>(), transcripts.segments("2026-11-28"))
        assertEquals(0L, transcripts.cursor("2026-11-28"))
        assertEquals(listOf("kept"), transcripts.segments("2026-11-30").map { it.text })
    }

    @Test
    fun `a day that was never recorded is not an error`() {
        val audio = store(0)
        assertEquals(0L, Purge.delete(listOf("2019-01-01"), audio, TranscriptStore(tmp())).bytes)
        assertEquals(listOf("2026-11-30"), audio.days())
    }

    @Test
    fun `a name that is not a day is refused`() {
        val audio = store(0)
        File(audio.root, "etc").apply { mkdirs(); File(this, "keep.txt").writeText("x") }
        assertEquals(0L, audio.deleteDay("etc"))
        assertEquals(0L, audio.deleteDay("../.."))
        assertTrue(File(audio.root, "etc/keep.txt").exists())
    }

    @Test
    fun `what the user is deciding about is said in KB, MB or GB`() {
        // A first day weighs a few hundred kilobytes; «0 MB» would read like nothing at all.
        assertEquals("1 KB", Purge.size(1_000))
        assertEquals("700 KB", Purge.size(700L shl 10))
        assertEquals("12 MB", Purge.size(12L shl 20))
        assertEquals("1.5 GB", Purge.size(1536L shl 20))
    }

    @Test
    fun `the same fix twice is one place`() {
        val log = PlaceLog(tmp()) { utc }
        log.add(Place(t0, 20.5881, -100.3889, 35f))
        log.add(Place(t0, 20.5881, -100.3889, 35f))
        log.add(Place(t0 + 600_000, 20.5881, -100.3889, 35f))
        assertEquals(2, log.places("2026-11-30").size)
    }

    @Test
    fun `a place is kept by day and found by the moment nearest it`() {
        val log = PlaceLog(tmp()) { utc }
        log.add(Place(t0, 20.5881, -100.3889, 35f))
        log.add(Place(t0 + 20 * 60_000, 20.6, -100.4, 12f))
        assertTrue(log.any())
        assertEquals(2, log.places("2026-11-30").size)
        assertEquals(t0, log.nearest(t0 + 60_000)?.atMs)
        assertEquals(t0 + 20 * 60_000, log.nearest(t0 + 19 * 60_000)?.atMs)
        assertNull("a fix an hour away is not where this started", log.nearest(t0 + 90 * 60_000))
        log.deleteDay("2026-11-30")
        assertFalse(log.any())
    }

    @Test
    fun `a place is written as coordinates and a maps link`() {
        val place = Place(t0, 20.5881, -100.3889, 35f)
        assertEquals("20.588100, -100.388900", place.coordinates())
        assertEquals("https://www.google.com/maps/search/?api=1&query=20.588100,-100.388900", place.mapsLink())
    }
}
