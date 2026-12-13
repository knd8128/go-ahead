package com.liveratti.digausted

import com.liveratti.digausted.pendant.ChunkCutter
import com.liveratti.digausted.pendant.FileBackedFileCursors
import com.liveratti.digausted.pendant.FileCursor
import com.liveratti.digausted.pendant.InMemoryFileCursors
import com.liveratti.digausted.pendant.OmiFileListing
import com.liveratti.digausted.pendant.OmiFileStorageStatus
import com.liveratti.digausted.pendant.OmiRingRecord
import com.liveratti.digausted.pendant.OmiStorage
import com.liveratti.digausted.pendant.OmiStorageDialect
import com.liveratti.digausted.pendant.OmiStorageStatus
import com.liveratti.digausted.pendant.PendantFileCursorStore
import com.liveratti.digausted.pendant.PendantFileSync
import com.liveratti.digausted.pendant.PendantOfflineSync
import com.liveratti.digausted.pendant.PendantSyncGate
import com.liveratti.digausted.pendant.PendantSyncPhase
import com.liveratti.digausted.pendant.PendantSyncStopReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The offline sync on the FILE dialect (fw 3.0.19, tag `Omi_CV1_v3.0.19`), driven by byte fixtures
 * built the way that firmware builds them:
 *
 * - the 440-byte blocks come from [StorageFixtures.FirmwarePacker], which is `write_to_storage`
 *   transcribed — **the same function in both dialects** (transport.c:1134-1167), which is why it
 *   is reused here;
 * - a file is those blocks concatenated, with no stamp between them (`write_to_file`, sd_card.c);
 * - a listing is `[count][ts u32 BE][size u32 BE]…`, oldest first (storage.c:283-345);
 * - a data notification is `[ts u32 BE][≤440 B]` (storage.c:523-569);
 * - one byte is a status, and `100` means "file sent whole, and deleted" (storage.c:700-732).
 *
 * ⚠️ What these cannot show is what a real unit does on the radio: the MTU it negotiates, its
 * pacing, and whether a real listing arrives before or after the STOP it was sent with. That is
 * the first sync against the hardware.
 *
 * Also holds the tests of [PendantSyncGate] and of the file cursor stores.
 */
class PendantFileSyncTest {

    // -- Fixtures -------------------------------------------------------------------------------

    private fun b(vararg v: Int) = StorageFixtures.b(*v)
    private fun List<ByteArray>.content(): List<List<Byte>> = map { it.toList() }
    private fun assertSame(expected: List<ByteArray>, actual: List<ByteArray>, message: String? = null) =
        assertEquals(message, expected.content(), actual.content())

    private fun listing(vararg files: Pair<Long, Long>): ByteArray {
        var bytes = byteArrayOf(files.size.toByte())
        for ((ts, size) in files) bytes += StorageFixtures.be32(ts) + StorageFixtures.be32(size)
        return bytes
    }

    private class FileFixture(val bytes: ByteArray, val frames: List<ByteArray>)

    /** [wanted] complete 440-byte blocks, and the frames that went into them. */
    private fun file(blocks: Int, seed: Int = 0): FileFixture {
        val packer = StorageFixtures.FirmwarePacker()
        val fed = mutableListOf<ByteArray>()
        var i = 0
        while (packer.written.size < blocks) {
            val frame = StorageFixtures.frames(1, seed + i)[0]
            packer.add(frame)
            fed.add(frame)
            i += 1
        }
        return FileFixture(packer.written.take(blocks).fold(ByteArray(0)) { acc, x -> acc + x }, fed)
    }

    /** The firmware's data notifications: the file's bytes cut at [chunk], each carrying the file's own stamp (storage.c:560-569). */
    private fun dataNotifications(bytes: ByteArray, stamp: Long, chunk: Int = 243): List<ByteArray> =
        (0 until bytes.size step chunk).map {
            StorageFixtures.be32(stamp) + bytes.copyOfRange(it, minOf(it + chunk, bytes.size))
        }

    private val ok = b(0)
    private val fileDone = b(100)

    /** A cursor store with no disk under it, that remembers what was forgotten. */
    private class Cursors(initial: Map<Long, FileCursor> = emptyMap()) : PendantFileCursorStore {
        val saved = initial.toMutableMap()
        val forgotten = mutableListOf<Long>()

        override fun cursor(timestamp: Long): FileCursor? = if (timestamp == 0L) null else saved[timestamp]

        override fun setCursor(timestamp: Long, bytes: Long, frames: Int) {
            if (timestamp == 0L) return
            saved[timestamp] = FileCursor(bytes, frames)
        }

        override fun forgetCursor(timestamp: Long) {
            forgotten.add(timestamp)
            saved.remove(timestamp)
        }
    }

    private inner class Harness(val cursors: Cursors = Cursors(), var room: Int = Int.MAX_VALUE) {
        val sent = mutableListOf<ByteArray>()
        val kept = mutableListOf<ChunkCutter.Chunk>()
        var persistSucceeds = true
        var time = 2_000_000_000.0
        val sync = PendantFileSync(
            send = { sent.add(it) },
            persist = { chunks ->
                if (persistSucceeds) kept.addAll(chunks)
                persistSucceeds
            },
            room = { room },
            now = { time },
            cursors = cursors,
        )

        /** Start, acknowledge the STOP, and answer with this listing. */
        fun begin(listing: ByteArray) {
            sync.start()
            sync.handle(ok) // the STOP's own ack
            sync.handle(listing)
        }

        /** Everything the firmware sends for one whole file. */
        fun deliver(file: ByteArray, stamp: Long, chunk: Int = 243) {
            sync.handle(ok) // the READ was accepted
            for (note in dataNotifications(file, stamp, chunk)) sync.handle(note)
            sync.handle(fileDone)
        }

        val reads: List<ByteArray> get() = sent.filter { (it[0].toInt() and 0xFF) == 0x11 }
        val frames: List<ByteArray> get() = kept.flatMap { it.packets }
        val firstBytes: List<Int> get() = sent.map { it[0].toInt() and 0xFF }
    }

    // -- The invariant this dialect exists to keep ----------------------------------------------

    /**
     * ⚠️⚠️ `0x12` is DELETE_FILE on this firmware (storage.c:35). The sync must never emit it,
     * whatever it is told — the pendant's own auto-delete, which runs only after it has sent every
     * byte of a file, is the only thing that may free audio.
     */
    @Test
    fun `no command it can send is a delete`() {
        val answers: List<ByteArray> = listOf(
            b(0), b(6), b(7), b(8), b(9), b(100),
            b(0xFF), ByteArray(0),
            listing(),
            listing(0L to 44_000L),
            listing(1_900_000_000L to 440L),
            listing(1_900_000_000L to 44_000L, 1_900_001_800L to 880L),
            StorageFixtures.info(0uL, 14uL),
            StorageFixtures.done(next = 7uL),
            b(0x03) + ByteArray(400) { 9 },
        )
        // Every pair of answers, in both orders, after a start.
        for (first in answers) {
            for (second in answers) {
                val harness = Harness()
                harness.sync.start()
                harness.sync.handle(first)
                harness.sync.handle(second)
                harness.time += PendantOfflineSync.STALL_TIMEOUT + 1
                harness.sync.tick()
                for (command in harness.sent) {
                    assertNotEquals(
                        "sent a DELETE after ${first.toList()} / ${second.toList()}",
                        0x12,
                        command[0].toInt() and 0xFF,
                    )
                }
            }
        }
    }

    /** And the commands it does send are only the three it is allowed. */
    @Test
    fun `it only ever lists reads and stops`() {
        val harness = Harness()
        val one = file(3, seed = 1)
        harness.begin(listing(1_900_000_000L to 1_320L))
        harness.deliver(one.bytes, 1_900_000_000L)
        harness.sync.handle(listing())
        assertEquals(listOf(0x03, 0x10, 0x11, 0x10), harness.firstBytes)
        assertEquals(PendantSyncPhase.Finished, harness.sync.phase)
    }

    // -- The happy path -------------------------------------------------------------------------

    @Test
    fun `it reads the oldest file and brings its frames home`() {
        val harness = Harness()
        val stamp = 1_900_000_000L
        val one = file(4, seed = 2)
        harness.begin(listing(stamp to one.bytes.size.toLong(), (stamp + 1_800) to 0L))
        // It asked for file 0 — the oldest — from the start.
        assertSame(listOf(b(0x11, 0x00, 0, 0, 0, 0)), harness.reads)
        harness.deliver(one.bytes, stamp)
        // Every frame the packer put in came back, in order.
        assertSame(one.frames.take(harness.frames.size), harness.frames)
        // 440 bytes hold three or four of these frames, so four blocks are a dozen at least — the
        // point of the floor is that whole blocks were not skipped, and the equality above is what
        // pins their order.
        assertTrue(harness.frames.size >= 12)
        assertEquals(4L, harness.sync.recordsDone)
        // The second file has nothing in it (fewer than one block), so the sync is done once the
        // fresh listing says so.
        harness.sync.handle(listing((stamp + 1_800) to 0L))
        assertEquals(PendantSyncPhase.Finished, harness.sync.phase)
    }

    /** The whole point of the dialect's cost: a file's audio is placed at the file's own second, then 20 ms a frame. */
    @Test
    fun `audio is placed at the files own second then twenty ms a frame`() {
        val harness = Harness()
        val stamp = 1_900_000_000L
        val one = file(2, seed = 3)
        harness.begin(listing(stamp to one.bytes.size.toLong()))
        harness.deliver(one.bytes, stamp)
        val chunk = harness.kept.first()
        assertEquals(stamp.toDouble(), chunk.startedAt, 0.0)
        assertEquals(0, harness.sync.estimatedRecords)
        assertEquals(0, harness.sync.untrustedClockRecords)
        // Its duration is its frames, so the SECOND file of a sync starts at its own stamp and not
        // after this one.
        assertEquals(harness.frames.size * OmiStorage.FRAME_SECONDS, harness.sync.secondsSynced, 0.0001)
    }

    /** A `TMP_` file (no clock when it was recorded) parses to timestamp 0 and must not be filed in 1970. */
    @Test
    fun `a file with no clock is placed by estimate and counted`() {
        val harness = Harness()
        val one = file(2, seed = 4)
        harness.begin(listing(0L to one.bytes.size.toLong()))
        harness.deliver(one.bytes, 0)
        val started = harness.kept.first().startedAt
        assertTrue(started < harness.time)
        assertTrue(started > harness.time - 60)
        assertTrue(harness.sync.estimatedRecords > 0)
    }

    /** A stamp in the future is a pendant clock that went wrong, not audio from tomorrow. */
    @Test
    fun `a stamp in the future is moved back and counted`() {
        val harness = Harness()
        val stamp = (harness.time + 86_400).toLong()
        val one = file(2, seed = 5)
        harness.begin(listing(stamp to one.bytes.size.toLong()))
        harness.deliver(one.bytes, stamp)
        assertTrue(harness.kept.first().startedAt <= harness.time)
        assertTrue(harness.sync.untrustedClockRecords > 0)
    }

    // -- Resuming -------------------------------------------------------------------------------

    @Test
    fun `a half read file resumes from the durable offset`() {
        val cursors = Cursors(mapOf(1_900_000_000L to FileCursor(bytes = 880, frames = 11)))
        val harness = Harness(cursors)
        val stamp = 1_900_000_000L
        harness.begin(listing(stamp to 2_200L))
        assertSame(listOf(b(0x11, 0x00) + StorageFixtures.be32(880)), harness.reads)
        val rest = file(3, seed = 6)
        harness.deliver(rest.bytes, stamp)
        // The audio continues where the durable frames left off, never at the file's start again.
        assertEquals(stamp + 11 * OmiStorage.FRAME_SECONDS, harness.kept.first().startedAt, 1e-9)
    }

    /** The cursor is a promise that the bytes are on the phone's disk, so it may not move when the write failed. */
    @Test
    fun `the cursor never moves in front of a failed write`() {
        val cursors = Cursors()
        val harness = Harness(cursors)
        val stamp = 1_900_000_000L
        val one = file(2, seed = 7)
        harness.persistSucceeds = false
        harness.begin(listing(stamp to one.bytes.size.toLong()))
        harness.sync.handle(ok)
        for (note in dataNotifications(one.bytes, stamp)) harness.sync.handle(note)
        harness.sync.handle(fileDone)
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.PersistFailed), harness.sync.phase)
        assertNull(cursors.saved[stamp])
        assertEquals(emptyList<Long>(), cursors.forgotten)
    }

    /**
     * A completed file is gone from the pendant, so its cursor must go too — otherwise a later
     * file created in the same second would resume into the middle of itself.
     */
    @Test
    fun `a completed file forgets its cursor`() {
        val cursors = Cursors()
        val harness = Harness(cursors)
        val stamp = 1_900_000_000L
        val one = file(2, seed = 8)
        harness.begin(listing(stamp to one.bytes.size.toLong()))
        harness.deliver(one.bytes, stamp)
        assertEquals(listOf(stamp), cursors.forgotten)
        assertNull(cursors.saved[stamp])
    }

    /**
     * ⚠️ The firmware does NOT delete the file it is still recording into (storage.c:722-726), so
     * a fresh listing hands it back. Reading it again for ever is the loop this guards.
     */
    @Test
    fun `a finished file the firmware kept is not read again`() {
        val harness = Harness()
        val stamp = 1_900_000_000L
        val one = file(2, seed = 9)
        val size = one.bytes.size.toLong()
        harness.begin(listing(stamp to size))
        harness.deliver(one.bytes, stamp)
        // The same file, still there, same size.
        harness.sync.handle(listing(stamp to size))
        assertEquals(PendantSyncPhase.Finished, harness.sync.phase)
        assertEquals(1, harness.reads.size)
    }

    /** A link that drops mid-file keeps what was durable and leaves the rest on the pendant, with the cursor pointing at it. */
    @Test
    fun `a dropped link keeps what arrived and remembers where`() {
        val cursors = Cursors()
        val harness = Harness(cursors)
        val stamp = 1_900_000_000L
        val one = file(6, seed = 10)
        harness.begin(listing(stamp to one.bytes.size.toLong()))
        harness.sync.handle(ok)
        for (note in dataNotifications(one.bytes.copyOfRange(0, 1_320), stamp)) harness.sync.handle(note)
        harness.sync.linkDropped()
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.LinkDropped), harness.sync.phase)
        assertFalse(harness.kept.isEmpty())
        assertEquals(1_320L, cursors.saved[stamp]?.bytes)
        assertEquals(harness.frames.size, cursors.saved[stamp]?.frames)
    }

    // -- Refusals -------------------------------------------------------------------------------

    /** A ring firmware's INFO reaching this machine means the dialect was chosen wrong: it must stop, not improvise. */
    @Test
    fun `a ring info stops the sync as a dialect mismatch`() {
        val harness = Harness()
        harness.sync.start()
        harness.sync.handle(ok)
        harness.sync.handle(StorageFixtures.info(0uL, 14uL))
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.Dialect), harness.sync.phase)
        assertEquals(listOf(0x03, 0x10), harness.firstBytes)
    }

    @Test
    fun `its error bytes end the sync`() {
        for (status in listOf(6, 7, 8, 9)) {
            val harness = Harness()
            harness.sync.start()
            harness.sync.handle(ok) // STOP's ack
            harness.sync.handle(b(status))
            assertEquals(
                "status $status",
                PendantSyncPhase.Stopped(PendantSyncStopReason.Pendant(status)),
                harness.sync.phase,
            )
        }
    }

    /** A data notification stamped for another file is an older transfer's tail, and its audio belongs to a different minute. */
    @Test
    fun `audio stamped for another file stops the sync`() {
        val harness = Harness()
        val stamp = 1_900_000_000L
        val one = file(2, seed = 11)
        harness.begin(listing(stamp to one.bytes.size.toLong()))
        harness.sync.handle(ok)
        harness.sync.handle(dataNotifications(one.bytes, stamp + 1)[0])
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.Inconsistent), harness.sync.phase)
    }

    /** Reading with no room left would only hand the pendant's audio to the disk cap to evict; the pendant is the safer place for it. */
    @Test
    fun `a full queue stops before it reads`() {
        val harness = Harness(room = 1_000)
        harness.begin(listing(1_900_000_000L to 44_000L))
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.QueueFull), harness.sync.phase)
        assertTrue(harness.reads.isEmpty())
    }

    /** An empty listing is a single `0` byte (storage.c:294-298) — the same byte the STOP is acked with, which is why the order matters. */
    @Test
    fun `an empty listing finishes the sync`() {
        val harness = Harness()
        harness.sync.start()
        harness.sync.handle(ok) // STOP's ack
        harness.sync.handle(ok) // the listing: nothing stored
        assertEquals(PendantSyncPhase.Finished, harness.sync.phase)
        assertTrue(harness.reads.isEmpty())
    }

    /**
     * A file smaller than one block has nothing parseable in it, and asking for it would make the
     * firmware answer nothing at all (`remaining == 0`, storage.c:360-364): a silent stall.
     */
    @Test
    fun `a file shorter than one block is left alone`() {
        val harness = Harness()
        harness.begin(listing(1_900_000_000L to 439L))
        assertEquals(PendantSyncPhase.Finished, harness.sync.phase)
        assertTrue(harness.reads.isEmpty())
    }

    @Test
    fun `a sync that stops hearing from the pendant gives up`() {
        val harness = Harness()
        harness.begin(listing(1_900_000_000L to 4_400L))
        harness.time += PendantOfflineSync.STALL_TIMEOUT + 1
        harness.sync.tick()
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.TimedOut), harness.sync.phase)
        // And it told the firmware to stop streaming, so it does not finish (and therefore
        // delete) a file nobody is receiving.
        assertEquals(listOf(0x03), listOf(harness.sent.last()[0].toInt() and 0xFF))
    }

    @Test
    fun `the users pause stops the sync and keeps what is in hand`() {
        val harness = Harness()
        val stamp = 1_900_000_000L
        val one = file(3, seed = 12)
        harness.begin(listing(stamp to one.bytes.size.toLong()))
        harness.sync.handle(ok)
        for (note in dataNotifications(one.bytes.copyOfRange(0, 880), stamp)) harness.sync.handle(note)
        harness.sync.pause()
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.Paused), harness.sync.phase)
        assertFalse(harness.kept.isEmpty())
    }

    // -- The listing parse, which is also the dialect gate ---------------------------------------

    @Test
    fun `the listing parse is strict about its own length`() {
        val good = listing(7L to 440L, 9L to 880L)
        assertEquals(2, OmiFileListing.parse(good)?.files?.size)
        // One byte short, one byte long, a count that lies, and the ceiling.
        assertNull(OmiFileListing.parse(good.copyOfRange(0, good.size - 1)))
        assertNull(OmiFileListing.parse(good + b(0)))
        assertNull(OmiFileListing.parse(b(5) + good.copyOfRange(1, good.size)))
        assertNull(OmiFileListing.parse(b(51) + ByteArray(51 * 8)))
        assertNull(OmiFileListing.parse(ByteArray(0)))
        assertEquals(emptyList<Any>(), OmiFileListing.parse(b(0))?.files)
        // A ring INFO is 31 bytes opening with 0x02: it must never read as a two-file listing
        // (which is 17).
        assertNull(OmiFileListing.parse(StorageFixtures.info(0uL, 3uL)))
    }

    @Test
    fun `a listing entry is big endian time then size`() {
        val listing = OmiFileListing.parse(listing(0x1234_5678L to 0x0000_01B8L))
        assertEquals(0x1234_5678L, listing?.files?.first()?.timestamp)
        assertEquals(440L, listing?.files?.first()?.size)
        assertEquals(1L, listing?.files?.first()?.blocks)
    }

    // -- The status read, which means something else here ----------------------------------------

    /**
     * ⚠️⚠️ Word 2 is a file count in this dialect and unread records on the ring (storage.c:159-172).
     * Reading one as the other is what made a pendant holding two half-hour files report a fifth
     * of a second.
     */
    @Test
    fun `the status read is bytes and a file count not records`() {
        val bytes = StorageFixtures.le32(880_000) + StorageFixtures.le32(2) + StorageFixtures.le32(0) +
            StorageFixtures.le32(0)
        val read = OmiFileStorageStatus.parse(bytes)
        assertEquals(880_000L, read?.usedBytes)
        assertEquals(2L, read?.fileCount)
        assertEquals(2_000L, read?.blocks)
        // The same bytes through the ring's reader would call those two files "2 records waiting",
        // which is 0.2 s instead of ~200 s.
        assertEquals(2L, OmiStorageStatus.parse(bytes)?.unreadRecords)
        assertNull(OmiFileStorageStatus.parse(bytes.copyOfRange(0, bytes.size - 1)))
    }

    // -- The dialect selector -------------------------------------------------------------------

    @Test
    fun `the dialect is chosen by the firmware revision`() {
        assertEquals(OmiStorageDialect.RING, OmiStorageDialect.forFirmware("3.0.21"))
        assertEquals(OmiStorageDialect.RING, OmiStorageDialect.forFirmware("3.0.22"))
        assertEquals(OmiStorageDialect.RING, OmiStorageDialect.forFirmware("3.1.0"))
        assertEquals(OmiStorageDialect.RING, OmiStorageDialect.forFirmware("4.0.0"))
        assertEquals(OmiStorageDialect.FILES, OmiStorageDialect.forFirmware("3.0.19"))
        assertEquals(OmiStorageDialect.FILES, OmiStorageDialect.forFirmware("3.0.20"))
        assertEquals(OmiStorageDialect.FILES, OmiStorageDialect.forFirmware("2.9.99"))
    }

    /**
     * ⚠️⚠️ The fallback leans to FILES on purpose: that is the dialect in which a wrong guess cannot
     * delete anything, because [PendantFileSync] has no command that deletes and will not read until
     * a listing parsed.
     */
    @Test
    fun `an unknown firmware falls back to the dialect that cannot delete`() {
        for (revision in listOf(null, "", "unknown", "CV1", "v", "-")) {
            assertEquals("revision ${revision ?: "null"}", OmiStorageDialect.FILES, OmiStorageDialect.forFirmware(revision))
        }
    }

    @Test
    fun `a build suffix does not change the dialect`() {
        assertEquals(OmiStorageDialect.RING, OmiStorageDialect.forFirmware("3.0.21-dirty"))
        assertEquals(OmiStorageDialect.FILES, OmiStorageDialect.forFirmware("3.0.19+omi"))
        assertEquals(0, OmiStorageDialect.semantic("3.0")?.third)
        assertEquals(0, OmiStorageDialect.semantic("3")?.second)
    }

    // -- The 440-byte packing is shared, and must stay shared -------------------------------------

    /**
     * If these two ever disagree, one dialect is parsing the other's audio wrong — including the
     * firmware's quirk of writing a length byte without its frame when the frame does not fit.
     */
    @Test
    fun `both dialects parse a block the same way`() {
        val one = file(3, seed = 13)
        for (index in 0 until 3) {
            val block = one.bytes.copyOfRange(index * 440, (index + 1) * 440)
            val viaFiles = OmiStorage.frames(block)
            val record = StorageFixtures.record(1_900_000_000, block)
            val viaRing = OmiRingRecord.parse(record)?.frames
            assertNotNull(viaRing)
            assertSame(viaRing!!, viaFiles, "block $index")
            assertFalse(viaFiles.isEmpty())
        }
    }

    // -- The cursor stores ------------------------------------------------------------------------

    @Test
    fun `in memory cursors never keep a tmp file and trim to the newest hundred`() {
        val store = InMemoryFileCursors()
        store.setCursor(0, 440, 3)
        assertNull(store.cursor(0))
        for (ts in 1L..105L) store.setCursor(ts, 440, 3)
        assertNull("the oldest are dropped", store.cursor(5))
        assertEquals(FileCursor(440, 3), store.cursor(6))
        assertEquals(FileCursor(440, 3), store.cursor(105))
        store.forgetCursor(105)
        assertNull(store.cursor(105))
    }

    @Test
    fun `file backed cursors survive a restart and tolerate garbage`() {
        val dir = Files.createTempDirectory("pendant-cursors").toFile()
        try {
            val target = File(dir, "cursors.txt")
            val first = FileBackedFileCursors(target)
            first.setCursor(1_900_000_000L, 880, 11)
            first.setCursor(1_900_001_800L, 440, 5)
            first.setCursor(0, 440, 1) // a TMP file is never remembered
            first.forgetCursor(1_900_001_800L)
            assertFalse("no temp file is left behind", File(dir, "cursors.txt.tmp").exists())

            val second = FileBackedFileCursors(target)
            assertEquals(FileCursor(880, 11), second.cursor(1_900_000_000L))
            assertNull(second.cursor(1_900_001_800L))
            assertNull(second.cursor(0))

            target.writeText("garbage\n1900000000 880 11\nx y z\n0 440 1\n")
            val third = FileBackedFileCursors(target)
            assertEquals(FileCursor(880, 11), third.cursor(1_900_000_000L))
            assertNull(third.cursor(0))
        } finally {
            dir.deleteRecursively()
        }
    }

    // -- The gate ---------------------------------------------------------------------------------

    @Test
    fun `the gate in automatic mode syncs once per link`() {
        val gate = PendantSyncGate(automatic = true)
        assertTrue(gate.allowsStart(alreadyRanThisLink = false))
        assertFalse(gate.allowsStart(alreadyRanThisLink = true))
    }

    @Test
    fun `the gate with the switch off waits for the tap and one tap is one run`() {
        val gate = PendantSyncGate(automatic = false)
        assertFalse(gate.allowsStart(alreadyRanThisLink = false))
        gate.request()
        // Honoured even after this link already synced once.
        assertTrue(gate.allowsStart(alreadyRanThisLink = true))
        gate.started()
        assertFalse(gate.allowsStart(alreadyRanThisLink = true))
    }

    /**
     * The run stalled after a few hundred records (timed out) and the link stayed up for hours, so
     * "once per link" never read the pendant again. A stall with the link up must come back.
     */
    @Test
    fun `a stalled run is retried on the same link`() {
        val gate = PendantSyncGate(automatic = true)
        gate.started()
        gate.ended(PendantSyncStopReason.TimedOut, madeProgress = true, now = 1000.0)
        val base = PendantSyncGate.RETRY_BASE
        assertFalse(gate.allowsStart(alreadyRanThisLink = true, now = 1000 + base - 1))
        assertTrue(gate.allowsStart(alreadyRanThisLink = true, now = 1000 + base))
        gate.started()
        assertEquals(1, gate.retriesThisLink)
        assertNull(gate.retryAt)
        // Spent: no second start until the next stop.
        assertFalse(gate.allowsStart(alreadyRanThisLink = true, now = 99_999.0))
    }

    @Test
    fun `retries back off while nothing comes home and reset on progress`() {
        val gate = PendantSyncGate(automatic = true)
        val base = PendantSyncGate.RETRY_BASE
        var now = 0.0
        val waits = mutableListOf<Double>()
        repeat(8) {
            gate.ended(PendantSyncStopReason.TimedOut, madeProgress = false, now = now)
            waits.add(gate.retryAt!! - now)
            now = gate.retryAt!!
            gate.started()
        }
        assertEquals(base, waits.first(), 0.0)
        assertEquals(base * 2, waits[1], 0.0)
        assertEquals(PendantSyncGate.RETRY_CAP, waits.last(), 0.0)
        assertTrue(waits.zipWithNext().all { (a, b) -> a <= b })
        gate.ended(PendantSyncStopReason.Inconsistent, madeProgress = true, now = now)
        assertEquals(base, gate.retryAt!! - now, 0.0)
    }

    @Test
    fun `only stops the pendant caused are retried`() {
        for (reason in listOf(PendantSyncStopReason.TimedOut, PendantSyncStopReason.Inconsistent, PendantSyncStopReason.Pendant(9))) {
            val gate = PendantSyncGate(automatic = true)
            gate.ended(reason, madeProgress = false, now = 0.0)
            assertNotNull("$reason", gate.retryAt)
        }
        // A dropped link has the reconnect, a pause the resume, a full queue or failed write need
        // the phone first, an unknown dialect never.
        val others = listOf(
            PendantSyncStopReason.LinkDropped,
            PendantSyncStopReason.Paused,
            PendantSyncStopReason.QueueFull,
            PendantSyncStopReason.PersistFailed,
            PendantSyncStopReason.Dialect,
        )
        for (reason in others) {
            val gate = PendantSyncGate(automatic = true)
            gate.ended(reason, madeProgress = false, now = 0.0)
            assertNull("$reason", gate.retryAt)
            assertFalse("$reason", gate.allowsStart(alreadyRanThisLink = true, now = 10_000.0))
        }
        val finished = PendantSyncGate(automatic = true)
        finished.ended(null, madeProgress = true, now = 0.0)
        assertNull(finished.retryAt)
    }

    @Test
    fun `with the switch off a stall waits for the tap`() {
        val gate = PendantSyncGate(automatic = false)
        gate.request()
        gate.started()
        gate.ended(PendantSyncStopReason.TimedOut, madeProgress = true, now = 0.0)
        assertFalse(gate.allowsStart(alreadyRanThisLink = true, now = 10_000.0))
    }

    @Test
    fun `a new link starts fresh`() {
        val gate = PendantSyncGate(automatic = true)
        gate.ended(PendantSyncStopReason.TimedOut, madeProgress = false, now = 0.0)
        gate.started()
        gate.ended(PendantSyncStopReason.TimedOut, madeProgress = false, now = 100.0)
        gate.linkEnded()
        assertNull(gate.retryAt)
        assertEquals(0, gate.retriesThisLink)
        assertTrue(gate.allowsStart(alreadyRanThisLink = false))
        gate.ended(PendantSyncStopReason.TimedOut, madeProgress = false, now = 0.0)
        assertEquals(PendantSyncGate.RETRY_BASE, gate.retryAt!!, 0.0)
    }
}
