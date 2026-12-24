package com.liveratti.digausted

import com.liveratti.digausted.drive.DriveApi
import com.liveratti.digausted.drive.DriveLedger
import com.liveratti.digausted.drive.DrivePlan
import com.liveratti.digausted.drive.DriveSync
import com.liveratti.digausted.drive.FreeRules
import com.liveratti.digausted.drive.HttpDrive
import com.liveratti.digausted.drive.Piece
import com.liveratti.digausted.pendant.ReconnectPolicy
import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.recording.PlaceRules
import com.liveratti.digausted.transcription.Untranscribed
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.12.0: the battery, the reconnects, and letting go of what is already in Drive (ADRs 0007, 0008). */
class ReleaseTwelveTest {
    private val utc = ZoneId.of("UTC")
    private val min = 60_000L

    /** 2026-11-30 10:00:00 UTC. */
    private val t0 = 1_796_032_800_000L
    private val day = "2026-11-30"
    private fun tmp(): File = Files.createTempDirectory("digausted-twelve").toFile().apply { deleteOnExit() }
    private fun chunk(at: Long) = AudioStore.Stored(File("unused.ogg"), at, 30_000)

    // -- the link ----------------------------------------------------------------------------

    @Test
    fun `a link that keeps falling waits 5, 15, 30 and then 60 seconds, and one that held waits nothing`() {
        val p = ReconnectPolicy()
        assertEquals(listOf(5_000L, 15_000L, 30_000L, 60_000L, 60_000L), List(5) { p.dropped(10_000) })
        p.up()
        assertEquals("coming up is not being stable", 60_000L, p.dropped(10_000))
        assertEquals(0L, p.dropped(ReconnectPolicy.STABLE_MS))
        assertEquals("a link that held starts the count again", 5_000L, p.dropped(10_000))
    }

    @Test
    fun `the passive wait grows to half an hour and starts over once the pendant is back`() {
        val p = ReconnectPolicy()
        assertEquals(listOf(5 * min, 10 * min, 20 * min, 30 * min, 30 * min), List(5) { p.passiveMs() })
        p.up()
        assertEquals(5 * min, p.passiveMs())
    }

    // -- the place ---------------------------------------------------------------------------

    @Test
    fun `only at the start means one point per conversation, and a failed one is still tried again`() {
        val never = PlaceRules.START_ONLY_MS
        assertTrue(PlaceRules.due(resumed = true, nowMs = t0, lastSampleMs = 0L, everyMs = never))
        assertFalse(PlaceRules.due(false, t0 + 24 * 60 * min, t0, never))
        assertFalse("before any fix at all", PlaceRules.due(false, t0, 0L, never))
        assertTrue(PlaceRules.due(false, t0 + min, t0, never, retryAtMs = t0 + min))
        assertFalse(PlaceRules.due(false, t0 + min - 1, t0, never, retryAtMs = t0 + min))
    }

    @Test
    fun `a phone that cannot be located is asked less and less, never less than the interval asks`() {
        assertEquals(listOf(1L, 2L, 4L, 8L, 10L, 10L), (1..6).map { PlaceRules.retryMs(it, 10 * min) / min })
        assertEquals(listOf(1L, 1L), (1..2).map { PlaceRules.retryMs(it, min) / min })
        assertEquals("start only has no interval to cap it", 30 * min, PlaceRules.retryMs(50, PlaceRules.START_ONLY_MS))
    }

    @Test
    fun `a conversation starts after the split of silence or after a double tap, not at every word`() {
        val split = 3 * min
        assertTrue(PlaceRules.opens(0L, t0, split, emptyList()))
        assertTrue(PlaceRules.opens(t0, t0 + split, split, emptyList()))
        assertFalse(PlaceRules.opens(t0, t0 + min, split, emptyList()))
        assertTrue(PlaceRules.opens(t0, t0 + min, split, listOf(t0 + 30_000)))
        assertFalse("a tap from before", PlaceRules.opens(t0, t0 + min, split, listOf(t0 - 1)))
        assertFalse("late audio is not a start", PlaceRules.opens(t0, t0 - 60 * min, split, emptyList()))
    }

    // -- names in Drive ----------------------------------------------------------------------

    private fun bridge(pieces: List<Untranscribed>, chunks: List<AudioStore.Stored>, early: List<Piece> = emptyList(), reserved: Set<String> = emptySet()) =
        DrivePlan.day(day, emptyList(), pieces, chunks, utc, t0 + 600 * min, transcribe = false, early = early, reserved = reserved)

    @Test
    fun `two pieces that start in the same minute are two files, and keep their names`() {
        val a = Untranscribed(t0, t0 + 20_000)
        val b = Untranscribed(t0 + 40_000, t0 + 60_000)
        val chunks = listOf(chunk(t0 - 5_000), chunk(t0 + 35_000))
        val first = bridge(listOf(a, b), chunks)
        assertEquals(listOf("2026-11-30_1000.ogg", "2026-11-30_1000-2.ogg"), first.map { it.name })
        val early = first.map { Piece(it.name.removeSuffix(".ogg"), it.startMs, it.endMs) }
        assertEquals(first.map { it.name }, bridge(listOf(a, b), chunks, early).map { it.name })
        // A ledger from before, where the second one had written over the first.
        val old = listOf(Piece("2026-11-30_1000", b.startMs, b.endMs))
        assertEquals(listOf("2026-11-30_1000-2.ogg", "2026-11-30_1000.ogg"), bridge(listOf(a, b), chunks, old).map { it.name })
    }

    // -- letting go of what is in Drive ------------------------------------------------------

    private class FakeDrive : DriveApi {
        val items = mutableMapOf<String, String?>()
        private var next = 0
        override fun createFolder(name: String, parent: String?) = "id${next++}".also { items[it] = parent }
        override fun exists(id: String) = id in items
        override fun children(folder: String) = items.filterValues { it == folder }.keys
        override fun create(name: String, parent: String, mime: String, file: File) = "id${next++}".also { items[it] = parent }
        override fun update(id: String, mime: String, file: File) {}
        override fun account(): String? = null
    }

    private fun uploaded(drive: FakeDrive, file: File, chunks: List<AudioStore.Stored>): DriveSync {
        val ledger = DriveLedger(file)
        val plan = bridge(listOf(Untranscribed(t0, t0 + 60_000)), chunks)
        for (p in plan) {
            val folder = ledger.folder("Go Ahead/$day") ?: drive.createFolder(day, null).also { ledger.setFolder("Go Ahead/$day", it) }
            ledger.setFile(p.key, drive.create(p.name, folder, p.mime, file), p.fingerprint, at = t0, startMs = p.startMs, endMs = p.endMs)
        }
        return DriveSync(drive, ledger, tmp())
    }

    @Test
    fun `a day leaves the phone only while Drive itself still has every chunk with someone talking`() {
        val chunks = listOf(chunk(t0), chunk(t0 + 30_000))
        val quiet = chunk(t0 + 300_000)
        val drive = FakeDrive()
        val file = File(tmp(), "ledger.json")
        val sync = uploaded(drive, file, chunks)
        assertTrue(sync.confirmed(day, chunks) { false })
        assertTrue(sync.confirmed(day, chunks + quiet) { it == quiet })
        assertFalse("speech that never went up", sync.confirmed(day, chunks + quiet) { false })
        assertFalse("another day has nothing in Drive", sync.confirmed("2026-11-29", chunks) { true })
        val audio = DriveLedger(file).audio(day).keys.single()
        drive.items.remove(audio)
        assertFalse("the user deleted the file in Drive", sync.confirmed(day, chunks) { false })
        assertFalse("nor when all the rest is silence", sync.confirmed(day, chunks) { true })
    }

    @Test
    fun `only days as old as the user said, and none while it is off`() {
        val days = listOf("2026-12-24", "2026-12-17", "2026-12-18", "2026-11-30")
        val today = LocalDate.of(2026, 12, 24)
        assertEquals(listOf("2026-11-30", "2026-12-17"), FreeRules.old(days, today, 7))
        assertEquals(emptyList<String>(), FreeRules.old(days, today, 0))
    }

    @Test
    fun `audio that comes late to a day already gone never writes over what Drive holds`() {
        val chunks = listOf(chunk(t0), chunk(t0 + 30_000))
        val file = File(tmp(), "ledger.json")
        uploaded(FakeDrive(), file, chunks)
        val ledger = DriveLedger(file)
        ledger.setFreed(day, t0 + min)
        val gone = DriveLedger(file).reserved(day)
        assertEquals(setOf("2026-11-30_1000"), gone)
        val late = Untranscribed(t0 + 10_000, t0 + 20_000)
        val plan = bridge(listOf(late), listOf(chunk(t0 + 5_000)), ledger.pieces(day).filter { it.base !in gone }, gone)
        assertEquals(listOf("2026-11-30_1000-2.ogg"), plan.map { it.name })
        // Once up, its own name is no longer reserved: the next run finds it.
        ledger.setFile(plan[0].key, "x", plan[0].fingerprint, at = t0 + 2 * min, startMs = plan[0].startMs, endMs = plan[0].endMs)
        assertEquals(gone, ledger.reserved(day))
        assertTrue(ledger.holds(plan[0]))
    }

    @Test
    fun `an upload that ends after its audio was deleted is protected too`() {
        val ledger = DriveLedger(File(tmp(), "ledger.json"))
        ledger.setFreed(day, t0 + min)
        ledger.setFile("$day/a.ogg", "x", "1+1", at = t0 + 5 * min, madeAt = t0)
        ledger.setFile("$day/b.ogg", "y", "2+1", at = t0 + 5 * min, madeAt = t0 + 2 * min)
        assertEquals(setOf("a"), ledger.reserved(day))
    }

    @Test
    fun `what was said and never became text goes to Drive under a name of its own`() {
        val plan = DrivePlan.audioOnly(day, listOf(Untranscribed(t0, t0 + 20_000)), listOf(chunk(t0)), setOf("2026-11-30_1000"), utc)
        assertEquals(listOf("2026-11-30_1000-2.ogg"), plan.map { it.name })
        assertEquals("$t0+30000", plan.single().fingerprint)
    }

    @Test
    fun `a day folder deleted for good holds nothing, and is not an error`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/drive/v3/files") { x -> x.sendResponseHeaders(404, -1); x.close() }
        server.start()
        try {
            assertEquals(emptySet<String>(), HttpDrive("t", "http://127.0.0.1:${server.address.port}").children("gone"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `a finished day is looked at again when late audio reaches it`() {
        val ledger = DriveLedger(File(tmp(), "ledger.json"))
        ledger.setDone(day, "Go Ahead")
        ledger.undone(day)
        assertFalse(ledger.isDone(day, "Go Ahead"))
    }

    @Test
    fun `the files of a folder are asked page by page, without the trash`() {
        val asked = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/drive/v3/files") { x ->
            asked += x.requestURI.query
            val body = if ("pageToken" in x.requestURI.query) """{"files":[{"id":"c"}]}""" else """{"nextPageToken":"n+1","files":[{"id":"a"},{"id":"b"}]}"""
            x.sendResponseHeaders(200, body.length.toLong())
            x.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        try {
            assertEquals(setOf("a", "b", "c"), HttpDrive("t", "http://127.0.0.1:${server.address.port}").children("f1"))
        } finally {
            server.stop(0)
        }
        assertEquals(2, asked.size)
        assertTrue(asked.all { it.contains("'f1' in parents and trashed = false") })
        assertTrue(asked[1].contains("pageToken=n+1"))
    }
}
