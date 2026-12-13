package com.liveratti.digausted

import com.liveratti.digausted.drive.DriveLedger
import com.liveratti.digausted.drive.DrivePlan
import com.liveratti.digausted.drive.Piece
import com.liveratti.digausted.pendant.LinkLedger
import com.liveratti.digausted.pendant.LinkReport
import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.transcription.Conversation
import com.liveratti.digausted.transcription.Segment
import com.liveratti.digausted.transcription.Untranscribed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId

/**
 * 0.9.0: the audio goes to Drive without waiting for its text and keeps its name when the text
 * comes; a failed upload says why; the week of the link reads as outages.
 */
class ReleaseNineTest {
    private val zone = ZoneId.of("America/Mexico_City")
    private val t0 = 1796626080000L // 2026-12-07 00:48 in Mexico City
    private val day = "2026-12-07"
    private val min = 60_000L
    private val split = 1 * min
    private val wait = 1 * min

    private fun chunks(from: Long, to: Long): List<AudioStore.Stored> =
        (from until to step 30_000L).map { AudioStore.Stored(File("x"), it, 30_000L) }

    @Test
    fun withTranscriptionOnTheAudioGoesUpBeforeItsText() {
        val audio = chunks(t0, t0 + 10 * min)
        val waiting = listOf(Untranscribed(t0, t0 + 10 * min))
        // Ended 3 minutes ago: past the split plus the wait.
        val plan = DrivePlan.day(day, emptyList(), waiting, audio, zone, t0 + 13 * min, transcribe = true, splitMs = split, waitMs = wait)
        assertEquals(listOf("2026-12-07_0048.ogg"), plan.map { it.name })
        assertEquals(t0, plan.single().startMs)
        // Still settling: nothing yet.
        val early = DrivePlan.day(day, emptyList(), waiting, audio, zone, t0 + 10 * min + 30_000, transcribe = true, splitMs = split, waitMs = wait)
        assertTrue(early.isEmpty())
    }

    @Test
    fun audioThatContinuesATranscribedConversationWaitsForIt() {
        val audio = chunks(t0, t0 + 10 * min)
        val c = Conversation(listOf(Segment(t0, t0 + 5 * min, "hola")))
        val waiting = listOf(Untranscribed(t0 + 5 * min + 10_000, t0 + 10 * min))
        val plan = DrivePlan.day(day, listOf(c), waiting, audio, zone, t0 + 30 * min, transcribe = true, splitMs = split, waitMs = wait)
        assertTrue(plan.isEmpty())
    }

    @Test
    fun theTextTakesTheNameItsAudioAlreadyHasInDrive() {
        val audio = chunks(t0, t0 + 10 * min)
        // The transcriber found the first words 70 s in: on its own it would be named 00:49.
        val c = Conversation(listOf(Segment(t0 + 70_000, t0 + 9 * min, "hola")))
        val early = listOf(Piece("2026-12-07_0048", t0, t0 + 10 * min))
        val names = DrivePlan.day(day, listOf(c), emptyList(), audio, zone, t0 + 30 * min, transcribe = true, splitMs = split, waitMs = wait, early = early)
            .map { it.name }
        assertEquals(listOf("2026-12-07_0048.ogg", "2026-12-07_0048.txt", "2026-12-07_0048.srt"), names)
        // Without it, the minute it started, as before.
        assertEquals(listOf("2026-12-07_0049"), DrivePlan.names(listOf(c), emptyList(), zone))
        // Two conversations out of one piece: only the first takes its name.
        val c2 = Conversation(listOf(Segment(t0 + 8 * min, t0 + 9 * min, "otra")))
        val c1 = Conversation(listOf(Segment(t0, t0 + min, "una")))
        assertEquals(listOf("2026-12-07_0048", "2026-12-07_0056"), DrivePlan.names(listOf(c1, c2), early, zone))
    }

    @Test
    fun theLedgerKeepsEachAudioStretchAndWhyAnUploadFailed() {
        val file = File(Files.createTempDirectory("nine").toFile(), "ledger.json")
        val ledger = DriveLedger(file)
        ledger.setFile("$day/2026-12-07_0048.ogg", "id1", "fp", startMs = t0, endMs = t0 + min)
        ledger.setFile("$day/2026-12-07_0048.txt", "id2", "fp")
        ledger.failed("$day/2026-12-07_0100.ogg", t0, 403)
        val again = DriveLedger(file)
        assertEquals(listOf(Piece("2026-12-07_0048", t0, t0 + min)), again.pieces(day))
        assertEquals(403, again.failureCode("$day/2026-12-07_0100.ogg"))
        again.clearFailure("$day/2026-12-07_0100.ogg")
        assertFalse(DriveLedger(file).hasFailed("$day/2026-12-07_0100.ogg"))
    }

    @Test
    fun aFailureWrittenBefore090StillReadsAsFailed() {
        val file = File(Files.createTempDirectory("nine").toFile(), "ledger.json")
        file.writeText("""{"failed":{"$day/a.ogg":1796626080000}}""")
        val ledger = DriveLedger(file)
        assertTrue(ledger.hasFailed("$day/a.ogg"))
        assertEquals(0, ledger.failureCode("$day/a.ogg"))
    }

    @Test
    fun theWeekOfTheLinkReadsAsOutages() {
        val l = LinkLedger()
        l.up(t0)
        l.down(t0 + 1_000, LinkLedger.Cause.RADIO, "GATT 8")
        l.up(t0 + 6_000)
        l.down(t0 + 10_000, LinkLedger.Cause.HIS_SWITCH, "stopped on the phone") // never a drop
        l.up(t0 + 20_000)
        l.down(t0 + 30_000, LinkLedger.Cause.RADIO, "GATT 19")
        l.up(t0 + 30_000 + 5 * min)
        l.down(t0 + 20 * min, LinkLedger.Cause.RADIO, "GATT 8")
        val now = t0 + 60 * min
        val o = LinkReport.outages(l.records, now)
        assertEquals(3, o.size)
        assertEquals(5_000L, o[0].awayMs(now))
        assertNull(o[2].upAt)
        val s = LinkReport.summary(o, now, zone)
        assertEquals(1, s.byAway[LinkReport.Away.UNDER_10S])
        assertEquals(1, s.byAway[LinkReport.Away.UNDER_10MIN])
        assertEquals(1, s.byAway[LinkReport.Away.LONGER])
        assertEquals(8 to 2, s.byCode.first())
        assertEquals(0 to 2, s.busiestHour)
        assertEquals(l.drops(now), o.size)
    }

    @Test
    fun holesBetweenChunksAreFoundAndTheReportCarriesNoWords() {
        val chunks = listOf(t0 to 30_000L, t0 + 30_002 to 30_000L, t0 + 90_000 to 30_000L)
        val holes = LinkReport.holes(chunks.map { it.first to it.second })
        assertEquals(1, holes.size)
        assertEquals(29_998L, holes.single().lengthMs)
        val text = LinkReport.text(LinkLedger().records, listOf(Triple(day, chunks, listOf(t0 to t0 + 120_000))), t0 + min, zone, listOf("app test"))
        assertTrue(text.contains("holes >= 5 s: 1"))
        assertTrue(text.contains("piece 2026-12-07 00:48:00 120 s"))
    }

    @Test
    fun theLinkKeepsAWeekOfABusyPendant() {
        val l = LinkLedger()
        repeat(200) { i ->
            l.up(t0 + i * 2 * min)
            l.down(t0 + i * 2 * min + min, LinkLedger.Cause.RADIO, "GATT 8")
        }
        // 95 drops a week used to overflow the 200 records and undercount.
        assertEquals(200, l.drops(t0 + 400 * min))
    }
}
