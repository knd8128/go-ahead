package com.liveratti.digausted

import com.liveratti.digausted.pendant.ChunkCutter
import com.liveratti.digausted.pendant.OmiOfflineTimeline
import com.liveratti.digausted.pendant.OmiRecordReassembler
import com.liveratti.digausted.pendant.OmiRingInfo
import com.liveratti.digausted.pendant.OmiRingRecord
import com.liveratti.digausted.pendant.OmiStorageDialect
import com.liveratti.digausted.pendant.OmiStorage
import com.liveratti.digausted.pendant.OmiStorageStatus
import com.liveratti.digausted.pendant.PendantOfflineSync
import com.liveratti.digausted.pendant.PendantSyncPhase
import com.liveratti.digausted.pendant.PendantSyncStopReason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Byte fixtures built the way the vendor firmware builds them (fw 3.0.21,
 * github.com/BasedHardware/omi), shared by [PendantStorageTest] and [PendantFileSyncTest]:
 *
 * - [FirmwarePacker] is `write_to_storage` (omi/firmware/omi/src/lib/core/transport.c:1140-1170)
 *   transcribed, INCLUDING its quirk: the 440-byte buffer is never cleared, and when a frame does
 *   not fit, its length byte is written without it — so every record carries stale bytes after its
 *   last real frame;
 * - records are `[UTC seconds u32 BE][440]` (sd_card.c:684-699);
 * - control notifications are storage.c's (`send_ring_info_response`, `send_done`, READ_BEGIN, DATA
 *   cut at the MTU).
 */
internal object StorageFixtures {
    class FirmwarePacker {
        var buffer = ByteArray(MAX_WRITE)
        var offset = 0
        val written = mutableListOf<ByteArray>()

        fun add(frame: ByteArray) {
            val size = frame.size
            val packetSize = size + 1
            if (offset + packetSize > MAX_WRITE - 1) {
                buffer[offset] = size.toByte() // the length byte, no frame
                written.add(buffer.copyOf())
                offset = packetSize
                buffer[0] = size.toByte()
                frame.copyInto(buffer, 1)
            } else if (offset + packetSize == MAX_WRITE - 1) {
                buffer[offset] = size.toByte()
                frame.copyInto(buffer, offset + 1)
                offset = 0
                written.add(buffer.copyOf())
            } else {
                buffer[offset] = size.toByte()
                frame.copyInto(buffer, offset + 1)
                offset += packetSize
            }
        }

        companion object {
            const val MAX_WRITE = 440
        }
    }

    fun b(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    fun be32(v: Long): ByteArray = ByteArray(4) { ((v shr (8 * (3 - it))) and 0xFF).toByte() }
    fun be16(v: Int): ByteArray = ByteArray(2) { ((v shr (8 * (1 - it))) and 0xFF).toByte() }
    fun be64(v: ULong): ByteArray = ByteArray(8) { ((v shr (8 * (7 - it))) and 0xFFuL).toByte() }
    fun le32(v: Long): ByteArray = ByteArray(4) { ((v shr (8 * it)) and 0xFF).toByte() }

    fun record(ts: Long, payload: ByteArray): ByteArray = be32(ts) + payload

    /** `send_ring_info_response` (storage.c:361-367), optionally with the custody v1 tail (PENDANT_RING_CUSTODY.md §1c). */
    fun info(read: ULong, write: ULong, dropped: ULong = 0uL, custody: ULong? = null): ByteArray {
        var bytes = b(0x02) + be64(read) + be64(write) + be32(1_000_000) + be64(dropped) + be16(444)
        if (custody != null) bytes += b(0x0F, 1) + be64(custody)
        return bytes
    }

    fun readBegin(start: ULong, count: Long): ByteArray = b(0x05) + be64(start) + be32(count)

    fun done(status: Int = 0, next: ULong): ByteArray = b(0x04, status) + be64(next)

    fun ack(status: Int): ByteArray = b(0x01, status)

    /** DATA notifications, the ring bytes cut at [chunk] (storage.c:568-572). */
    fun dataNotifications(records: List<ByteArray>, chunk: Int = 243): List<ByteArray> {
        val all = records.fold(ByteArray(0)) { acc, r -> acc + r }
        return (0 until all.size step chunk).map { b(0x03) + all.copyOfRange(it, minOf(it + chunk, all.size)) }
    }

    /**
     * Opus-shaped frames of varying size (VBR at 32 kbps hovers near 80 B), each opening with the
     * pendant encoder's TOC byte (`0xB8`, measured on 197 049 real packets) as the resync in
     * `OmiRecordReassembler` expects.
     */
    fun frames(count: Int, seed: Int = 0): List<ByteArray> = (0 until count).map { i ->
        val size = 60 + ((i * 37 + seed * 11) % 100) // 60…159, under the 160 max
        ByteArray(size) { k -> if (k == 0) 0xB8.toByte() else ((k + i + seed) and 0xFF).toByte() }
    }

    /** N complete records from the packer, stamped from [ts] one second per ~10 records (≈ what 100 ms records do). */
    fun records(wanted: Int, ts: Long, seed: Int = 0): Pair<List<ByteArray>, List<ByteArray>> {
        val packer = FirmwarePacker()
        val fed = mutableListOf<ByteArray>()
        var i = 0
        while (packer.written.size < wanted) {
            val frame = frames(1, seed + i)[0]
            packer.add(frame)
            fed.add(frame)
            i += 1
        }
        val records = packer.written.take(wanted).mapIndexed { index, payload -> record(ts + index / 10, payload) }
        return records to fed
    }

    /**
     * Records of pseudo-random Opus-shaped bytes (the regular fixtures can hide a cut shifted by
     * one byte), stamped one second apart from [ts] with an optional jump before record [jumpAt].
     */
    fun noisyRecords(count: Int, ts: Long, seed: ULong, jumpAt: Int? = null, jump: Long = 0): List<ByteArray> {
        var state = seed
        fun next(): Int {
            state = state * 6_364_136_223_846_793_005uL + 1_442_695_040_888_963_407uL
            return ((state shr 33) and 0xFFuL).toInt()
        }
        val packer = FirmwarePacker()
        while (packer.written.size < count) {
            val size = 60 + next() % 110
            val frame = ByteArray(size)
            frame[0] = 0xB8.toByte()
            for (k in 1 until size) frame[k] = next().toByte()
            packer.add(frame)
        }
        return packer.written.take(count).mapIndexed { index, payload ->
            val extra = if (jumpAt != null && index >= jumpAt) jump else 0L
            record(ts + index / 3 + extra, payload)
        }
    }

    /** Byte arrays compare by content once they are lists. */
    fun List<ByteArray>.content(): List<List<Byte>> = map { it.toList() }
}

class PendantStorageTest {
    private fun List<ByteArray>.content(): List<List<Byte>> = map { it.toList() }

    private fun assertSame(expected: List<ByteArray>, actual: List<ByteArray>, message: String? = null) =
        assertEquals(message, expected.content(), actual.content())

    private fun assertBytes(expected: ByteArray, actual: ByteArray?, message: String? = null) =
        assertEquals(message, expected.toList(), actual?.toList())

    private fun ringRecords(list: List<ByteArray>): List<OmiRingRecord> = list.mapNotNull { OmiRingRecord.parse(it) }

    /** Test-only: a record from parts, the way the Swift suite builds one. */
    private fun ringRecord(timestamp: Long?, frames: List<ByteArray>): OmiRingRecord {
        var payload = ByteArray(0)
        for (frame in frames) payload += byteArrayOf(frame.size.toByte()) + frame
        payload += ByteArray(maxOf(0, 440 - payload.size))
        return OmiRingRecord.parse(be32(timestamp ?: 0) + payload.copyOf(440))!!
    }

    private fun be32(v: Long) = StorageFixtures.be32(v)
    private fun b(vararg v: Int) = StorageFixtures.b(*v)
    private fun makeRecords(wanted: Int, ts: Long, seed: Int = 0) = StorageFixtures.records(wanted, ts, seed)
    private fun info(read: ULong, write: ULong, dropped: ULong = 0uL, custody: ULong? = null) =
        StorageFixtures.info(read, write, dropped, custody)

    private val five = List(5) { byteArrayOf(1) }

    // -- Parsing ---------------------------------------------------------------------------

    @Test
    fun `the status read is four little endian words`() {
        val bytes = StorageFixtures.le32(4440) + StorageFixtures.le32(10) + StorageFixtures.le32(99) +
            StorageFixtures.le32(1)
        val status = OmiStorageStatus.parse(bytes)
        assertEquals(10L, status?.unreadRecords)
        assertEquals(4440L, status?.usedBytes)
        assertEquals(true, status?.rtcValid)
        assertNull(OmiStorageStatus.parse(bytes.copyOfRange(0, 15)))
    }

    @Test
    fun `info parses big endian and knows legacy from custody`() {
        val legacy = OmiRingInfo.parse(info(7uL, 300uL, dropped = 2uL))
        assertEquals(7uL, legacy?.readSeq)
        assertEquals(300uL, legacy?.writeSeq)
        assertEquals(293uL, legacy?.unreadRecords)
        assertEquals(2uL, legacy?.droppedRecords)
        assertEquals(444, legacy?.recordSize)
        assertEquals("31 bytes is fw 3.0.21: it frees on its own", false, legacy?.custody)
        val custody = OmiRingInfo.parse(info(0uL, 10uL, custody = 0xABCDuL))
        assertEquals(true, custody?.custody)
        assertEquals(0xABCDuL, custody?.ringId)
    }

    @Test
    fun `commands are the firmwares byte layouts`() {
        assertBytes(
            b(0x11, 0, 0, 0, 0, 0, 0, 0x01, 0x02, 0, 0, 0x01, 0x2C),
            OmiStorage.readCommand(0x0102uL, 300),
        )
        assertEquals("storage.c:636 accepts 9 or 13 bytes only", 13, OmiStorage.readCommand(1uL, 1).size)
        assertBytes(
            b(0x15) + StorageFixtures.be64(1uL) + StorageFixtures.be64(2uL),
            OmiStorage.advanceIdCommand(1uL, 2uL),
        )
        assertBytes(b(0x03), OmiStorage.stopCommand())
        assertBytes(b(0x10), OmiStorage.infoCommand())
        // transport.c:250 memcpy into a uint32 on a little-endian core.
        assertBytes(StorageFixtures.le32(1_760_000_000), OmiStorage.timeSyncValue(1_760_000_000.9))
    }

    @Test
    fun `the storage and time uuids are the firmwares`() {
        assertEquals("30295780-4301-eabd-2904-2849adfeae43", OmiStorage.SERVICE.toString())
        assertEquals("30295781-4301-eabd-2904-2849adfeae43", OmiStorage.CONTROL.toString())
        assertEquals("30295782-4301-eabd-2904-2849adfeae43", OmiStorage.STATUS.toString())
        assertEquals("19b10030-e8f2-537e-4f6c-d104768a1214", OmiStorage.TIME_SERVICE.toString())
        assertEquals("19b10031-e8f2-537e-4f6c-d104768a1214", OmiStorage.TIME_WRITE.toString())
        assertEquals("19b10032-e8f2-537e-4f6c-d104768a1214", OmiStorage.TIME_READ.toString())
    }

    @Test
    fun `records from the firmwares packer give back every frame`() {
        val (records, fed) = makeRecords(40, 1_760_000_000)
        val parsed = ringRecords(records).flatMap { it.frames }
        // The frames still in the packer's open buffer are not in any record yet.
        assertSame(fed.take(parsed.size), parsed)
        assertTrue(parsed.size > 100) // 40 records of ~3-4 frames each
        assertTrue(fed.size - parsed.size <= 8)
    }

    @Test
    fun `the stale tail after a length byte without its frame is never parsed`() {
        // Fill to offset 300, then a 150-byte frame does not fit (300+151 > 439): the firmware
        // writes 150 at [300] and flushes. Bytes 301… are whatever an OLDER fill left — here, junk
        // that looks like frames.
        val packer = StorageFixtures.FirmwarePacker()
        packer.buffer = ByteArray(440) { 0x05 } // stale "len 5" everywhere
        repeat(3) { packer.add(ByteArray(99) { 1 }) } // 3 × 100 = 300
        packer.add(ByteArray(150) { 2 })
        assertEquals(1, packer.written.size)
        val record = OmiRingRecord.parse(StorageFixtures.record(1_760_000_000, packer.written[0]))
        assertEquals("the 150 at [300] ends it; the stale 5s are not frames", 3, record?.frames?.size)
    }

    @Test
    fun `a frame that exactly reaches the boundary is not invented`() {
        // offset + 1 + len == 440: the firmware's overflow branch (it never stores a frame ending
        // at index 439), so the bytes are stale.
        val payload = ByteArray(440)
        payload[0] = 9
        payload[10] = 129.toByte() // 10 + 1 + 129 == 140 fits
        payload[140] = 255.toByte() // 140 + 1 + 255 == 396 fits
        payload[396] = 43 // 396 + 1 + 43 == 440: stale, must not parse
        val record = OmiRingRecord.parse(StorageFixtures.record(1_760_000_000, payload))
        assertEquals(listOf(9, 129, 255), record?.frames?.map { it.size })
    }

    @Test
    fun `an unset rtc stamp carries no time`() {
        val payload = ByteArray(440)
        assertNull(OmiRingRecord.parse(StorageFixtures.record(0, payload))?.timestamp)
        assertNull(
            "custody v1 §5: bit 31 = seconds since boot",
            OmiRingRecord.parse(StorageFixtures.record(0x8000_0100L, payload))?.timestamp,
        )
    }

    @Test
    fun `records reassemble across mtu cuts`() {
        val (records, _) = makeRecords(5, 1_760_000_000)
        val reassembler = OmiRecordReassembler()
        val out = mutableListOf<ByteArray>()
        for (note in StorageFixtures.dataNotifications(records, chunk = 100)) {
            out += reassembler.append(note.copyOfRange(1, note.size))
        }
        assertSame(records, out)
        assertEquals(0, reassembler.pendingBytes)
    }

    /**
     * One notification lost on a failing link shifted every later cut into the audio, and hundreds
     * of pieces of a day were filed between 1970 and 2038. The cut must find its way back to the
     * next record.
     */
    @Test
    fun `a lost notification costs one record not the rest of the window`() {
        val (records, _) = makeRecords(12, 1_760_000_000)
        val notes = StorageFixtures.dataNotifications(records, chunk = 100).toMutableList()
        notes.removeAt(7) // inside record 1 (bytes 700…799 of 444 × 12)
        val reassembler = OmiRecordReassembler()
        val out = mutableListOf<ByteArray>()
        for (note in notes) out += reassembler.append(note.copyOfRange(1, note.size))
        // Records 0 and 2…11 come back intact; record 1 lost its bytes.
        assertEquals(records[0].toList(), out.first().toList())
        assertSame(records.drop(2), out.takeLast(10))
        assertFalse(
            "no cut lands inside the audio and reads Opus as a date",
            out.any { rec ->
                val stamp = OmiRingRecord.parse(rec)?.timestamp
                stamp != null && (stamp < 1_760_000_000L || stamp > 1_760_000_100L)
            },
        )
        assertTrue(reassembler.skippedBytes > 0)
        assertTrue(reassembler.skippedBytes < OmiStorage.RECORD_BYTES)
    }

    @Test
    fun `a loss anywhere never files audio under a foreign date`() {
        val ts = 1_795_000_000L
        for (seed in 1..20) {
            for (chunk in listOf(61, 243)) {
                val records = StorageFixtures.noisyRecords(10, ts, seed.toULong())
                val notes = StorageFixtures.dataNotifications(records, chunk)
                for (lost in 1 until notes.size - 1) {
                    val copy = notes.toMutableList()
                    copy.removeAt(lost)
                    val reassembler = OmiRecordReassembler()
                    val out = mutableListOf<ByteArray>()
                    for (note in copy) out += reassembler.append(note.copyOfRange(1, note.size))
                    out += reassembler.finish()
                    for (rec in out) {
                        val stamp = OmiRingRecord.parse(rec)?.timestamp ?: 0L
                        assertTrue(
                            "seed $seed, lost note $lost: a cut read $stamp as a date",
                            stamp >= ts && stamp <= ts + 10,
                        )
                    }
                    val intact = out.count { rec -> records.any { it.contentEquals(rec) } }
                    assertTrue("seed $seed, lost note $lost", intact >= 8)
                }
            }
        }
    }

    @Test
    fun `a real jump in the stamps loses nothing`() {
        val records = StorageFixtures.noisyRecords(9, 1_795_000_000, 42uL, jumpAt = 5, jump = 3_600)
        val reassembler = OmiRecordReassembler()
        val out = mutableListOf<ByteArray>()
        for (note in StorageFixtures.dataNotifications(records, 243)) {
            out += reassembler.append(note.copyOfRange(1, note.size))
        }
        out += reassembler.finish()
        assertSame(records, out)
        assertEquals(0, reassembler.skippedBytes)
    }

    @Test
    fun `the toc is learned from the window not hard coded`() {
        // Another encoder config: frames opening with 0x48 (SILK WB 20 ms).
        val packer = StorageFixtures.FirmwarePacker()
        var i = 0
        while (packer.written.size < 6) {
            val size = 70 + i % 40
            packer.add(ByteArray(size) { k -> if (k == 0) 0x48 else ((k + i) and 0xFF).toByte() })
            i += 1
        }
        val records = packer.written.take(6).map { StorageFixtures.record(1_760_000_000, it) }
        val reassembler = OmiRecordReassembler()
        val out = mutableListOf<ByteArray>()
        for (note in StorageFixtures.dataNotifications(records, chunk = 180)) {
            out += reassembler.append(note.copyOfRange(1, note.size))
        }
        assertSame(records, out)
        assertEquals(0x48, reassembler.toc)
        assertEquals(0, reassembler.skippedBytes)
    }

    @Test
    fun `a never filled record is still a record`() {
        val zero = StorageFixtures.record(0, ByteArray(440))
        assertTrue(OmiRecordReassembler.isRecord(zero, 0xB8))
    }

    // -- Time -----------------------------------------------------------------------------------

    @Test
    fun `a continuous run keeps twenty ms per frame from its first stamp`() {
        val timeline = OmiOfflineTimeline()
        val a = timeline.place(ringRecord(1000, five)) { 0.0 }
        val b = timeline.place(ringRecord(1000, five)) { 0.0 }
        val c = timeline.place(ringRecord(1001, five)) { 0.0 }
        // stamp = last frame's second → first frame at stamp + 0.5 − 0.1
        assertEquals(1000.4, a.startedAt, 1e-9)
        assertTrue(a.newRun)
        assertEquals(1000.5, b.startedAt, 1e-9)
        assertFalse("a one-second stamp jitter is not a gap", b.newRun)
        assertEquals(1000.6, c.startedAt, 1e-9)
        assertEquals(0, timeline.estimatedRecords)
    }

    @Test
    fun `a jump in the stamps is a pause in the day`() {
        // mic.c:445-448: after 10 s of silence the mic sleeps, nothing is stored, and the next
        // record's stamp jumps.
        val timeline = OmiOfflineTimeline()
        timeline.place(ringRecord(1000, five)) { 0.0 }
        val later = timeline.place(ringRecord(1060, five)) { 0.0 }
        assertTrue(later.newRun)
        assertEquals(1060.4, later.startedAt, 1e-9)
    }

    @Test
    fun `an untimed record with nothing before it is estimated and counted`() {
        val timeline = OmiOfflineTimeline()
        val placed = timeline.place(ringRecord(null, listOf(byteArrayOf(1)))) { 5000.0 }
        assertEquals(5000.0, placed.startedAt, 0.0)
        assertEquals(1, timeline.estimatedRecords)
    }

    // -- The sync loop ----------------------------------------------------------------------

    /** Everything the machine did, in order — so "persisted BEFORE the next command" is an assertion about sequence, not about totals. */
    private class Harness {
        sealed class Event {
            class Sent(val data: ByteArray) : Event()
            class Persisted(val chunks: Int, val frames: Int) : Event()
        }

        val events = mutableListOf<Event>()
        var persistOk = true
        var room = Int.MAX_VALUE
        val advanced = mutableListOf<PendantOfflineSync.Frontier>()
        val chunks = mutableListOf<ChunkCutter.Chunk>()
        var clock = 1_760_100_000.0
        var savedFrontier: PendantOfflineSync.Frontier? = null
        var clockOffset: Double? = null
        var notBefore: Double? = null

        val sync: PendantOfflineSync by lazy {
            PendantOfflineSync(
                send = { events.add(Event.Sent(it)) },
                persist = { cs ->
                    events.add(Event.Persisted(cs.size, cs.sumOf { it.packets.size }))
                    if (persistOk) chunks += cs
                    persistOk
                },
                room = { room },
                now = { clock },
                savedFrontier = savedFrontier,
                clockOffset = clockOffset,
                notBefore = notBefore,
                onAdvanced = { advanced.add(it) },
            )
        }

        val sent: List<ByteArray> get() = events.filterIsInstance<Event.Sent>().map { it.data }

        fun deliver(records: List<ByteArray>, start: ULong, next: ULong? = null) {
            sync.handle(StorageFixtures.readBegin(start, records.size.toLong()))
            for (note in StorageFixtures.dataNotifications(records)) sync.handle(note)
            sync.handle(StorageFixtures.done(next = next ?: (start + records.size.toULong())))
        }
    }

    private fun Harness.sentFirst(): List<Int> = sent.map { it[0].toInt() and 0xFF }

    @Test
    fun `fw 3_0_21 reads in windows and persists each before asking again`() {
        val h = Harness()
        val (records, fed) = makeRecords(450, 1_760_000_000)
        h.sync.start()
        assertSame(listOf(b(0x03), b(0x10)), h.sent)
        h.sync.handle(StorageFixtures.ack(0)) // the opening STOP, acknowledged
        h.sync.handle(info(1000uL, 1450uL))
        assertBytes(OmiStorage.readCommand(1000uL, 300), h.sent.last())

        h.deliver(records.subList(0, 300), start = 1000uL)
        // The window went to the queue, and only THEN was the pendant told it may let go of the
        // in-flight tail — and then the next one asked.
        val before = h.events[h.events.size - 2]
        if (before !is Harness.Event.Persisted) {
            fail("the window must be persisted before the ADVANCE: ${h.events}")
            return
        }
        assertTrue(before.chunks > 0)
        assertBytes(OmiStorage.advanceCommand(1300uL), h.sent.last())
        h.sync.handle(StorageFixtures.ack(0))
        assertBytes(OmiStorage.readCommand(1300uL, 150), h.sent.last())

        h.deliver(records.subList(300, 450), start = 1300uL)
        assertBytes(
            OmiStorage.advanceCommand(1450uL),
            h.sent.last(),
            "the LAST window's tail is freed too, or the next connect reads it twice",
        )
        h.sync.handle(StorageFixtures.ack(0))
        assertBytes(b(0x10), h.sent.last(), "the end re-asks INFO: the first READ flushes a batch")
        h.sync.handle(info(1450uL, 1450uL))
        assertEquals(PendantSyncPhase.Finished, h.sync.phase)

        // Every frame the firmware stored came home, in order, nothing invented.
        val home = h.chunks.flatMap { it.packets }
        val stored = ringRecords(records).flatMap { it.frames }
        assertSame(stored, home)
        assertSame(fed.take(home.size), home)
        assertEquals(1.0, h.sync.progress!!, 0.0)
        assertEquals(home.size * 0.02, h.sync.secondsSynced, 1e-6)
        // Legacy: never a ring-scoped ADVANCE, never a CLEAR.
        assertFalse(h.sentFirst().any { it == 0x13 || it == 0x15 })
        // The chunks carry the pendant's clock, not the phone's.
        assertEquals(1_760_000_000.5 - 0.1, h.chunks.first().startedAt, 0.2)
        assertTrue(h.chunks.all { it.packets.size <= 1500 })
    }

    @Test
    fun `custody firmware is told to advance only after the window is durable`() {
        val h = Harness()
        val (records, _) = makeRecords(10, 1_760_000_000)
        h.sync.start()
        h.sync.handle(info(50uL, 60uL, custody = 0xBEEFuL))
        h.deliver(records, start = 50uL)
        val tail = h.events.takeLast(2)
        assertEquals(2, tail.size)
        assertTrue("persist first: ${h.events}", tail[0] is Harness.Event.Persisted)
        assertBytes(OmiStorage.advanceIdCommand(0xBEEFuL, 60uL), (tail[1] as Harness.Event.Sent).data)
        assertEquals(PendantSyncPhase.Advancing, h.sync.phase)
        h.sync.handle(StorageFixtures.ack(0))
        assertEquals(listOf(PendantOfflineSync.Frontier(0xBEEFuL, 60uL)), h.advanced)
        assertBytes(b(0x10), h.sent.last())
    }

    @Test
    fun `a window the queue could not write is never advanced past`() {
        val h = Harness()
        h.persistOk = false
        val (records, _) = makeRecords(10, 1_760_000_000)
        h.sync.start()
        h.sync.handle(info(0uL, 10uL, custody = 7uL))
        h.deliver(records, start = 0uL)
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.PersistFailed), h.sync.phase)
        assertFalse(h.sentFirst().any { it == 0x15 })
        assertTrue(h.advanced.isEmpty())
    }

    @Test
    fun `no room in the queue means no read`() {
        val h = Harness()
        h.room = 1000
        h.sync.start()
        h.sync.handle(info(0uL, 400uL))
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.QueueFull), h.sync.phase)
        assertSame(listOf(b(0x03), b(0x10)), h.sent) // nothing was read, so nothing was freed
    }

    @Test
    fun `a dropped link keeps the whole records that arrived`() {
        val h = Harness()
        val (records, _) = makeRecords(20, 1_760_000_000)
        h.sync.start()
        h.sync.handle(info(0uL, 20uL))
        h.sync.handle(StorageFixtures.readBegin(0uL, 20))
        val notes = StorageFixtures.dataNotifications(records)
        for (note in notes.take(notes.size / 2)) h.sync.handle(note)
        val sentBefore = h.sent.size
        h.sync.linkDropped()
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.LinkDropped), h.sync.phase)
        assertEquals("no radio to write to", sentBefore, h.sent.size)
        val whole = ringRecords(records.take(h.sync.recordsDone.toInt()))
        assertTrue(whole.isNotEmpty())
        assertSame(whole.flatMap { it.frames }, h.chunks.flatMap { it.packets })
    }

    @Test
    fun `a done that disagrees with what arrived stops without advancing`() {
        val h = Harness()
        val (records, _) = makeRecords(10, 1_760_000_000)
        h.sync.start()
        h.sync.handle(info(0uL, 10uL, custody = 3uL))
        h.deliver(records, start = 0uL, next = 11uL)
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.Inconsistent), h.sync.phase)
        assertFalse(h.sentFirst().any { it == 0x15 })
        assertFalse("the audio that did arrive is still kept", h.chunks.isEmpty())
    }

    @Test
    fun `a refused read is a stop not a retry loop`() {
        val h = Harness()
        h.sync.start()
        h.sync.handle(info(0uL, 10uL))
        h.sync.handle(StorageFixtures.ack(OmiStorage.STATUS_SEQ_OUT_OF_RANGE))
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.Pendant(10)), h.sync.phase)
        assertBytes(OmiStorage.stopCommand(), h.sent.last())
    }

    @Test
    fun `a silent pendant times out`() {
        val h = Harness()
        h.sync.start()
        h.clock += PendantOfflineSync.STALL_TIMEOUT + 1
        h.sync.tick()
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.TimedOut), h.sync.phase)
    }

    @Test
    fun `an empty ring finishes at once`() {
        val h = Harness()
        h.sync.start()
        h.sync.handle(info(5uL, 5uL))
        assertEquals(PendantSyncPhase.Finished, h.sync.phase)
        assertSame(listOf(b(0x03), b(0x10)), h.sent)
    }

    @Test
    fun `custody replays its saved frontier on the same ring only`() {
        val same = Harness()
        same.savedFrontier = PendantOfflineSync.Frontier(9uL, 40uL)
        same.sync.start()
        same.sync.handle(info(30uL, 50uL, custody = 9uL))
        assertBytes(OmiStorage.advanceIdCommand(9uL, 40uL), same.sent.last())
        same.sync.handle(StorageFixtures.ack(0))
        assertBytes(OmiStorage.readCommand(40uL, 10), same.sent.last())

        val other = Harness()
        other.savedFrontier = PendantOfflineSync.Frontier(8uL, 40uL) // a cleared / re-made ring
        other.sync.start()
        other.sync.handle(info(30uL, 50uL, custody = 9uL))
        assertBytes(OmiStorage.readCommand(30uL, 20), other.sent.last())
    }

    // -- A clock that went wrong (fw 3.0.21 rtc.c:199-216) ------------------------------------

    @Test
    fun `the time read is little endian and zero means unset`() {
        assertEquals(1_760_000_000L, OmiStorage.deviceTime(StorageFixtures.le32(1_760_000_000)))
        assertNull("RTC unset: no offset to learn", OmiStorage.deviceTime(b(0, 0, 0, 0)))
        assertNull(OmiStorage.deviceTime(b(1, 2)))
    }

    @Test
    fun `a backward step is a restored clock moved by the measured offset`() {
        // Phone set the clock at 08:00 (28_800); recorded until 10:00; the battery ran flat; at
        // 19:00 the pendant booted with its clock restored to 08:00 and kept stamping. Read at
        // 21:00, its clock said 10:00: 11 h behind.
        val offset = 11.0 * 3600
        val timeline = OmiOfflineTimeline(clockOffset = offset)
        val morning = timeline.place(ringRecord(36_000, five)) { 0.0 }
        assertEquals("trusted: kept as stamped", 36_000.4, morning.startedAt, 1e-9)
        val evening = timeline.place(ringRecord(28_805, five)) { 0.0 }
        assertTrue(evening.newRun)
        assertEquals("19:00 by the phone, not 08:00", 28_805.4 + offset, evening.startedAt, 1e-9)
        // A pause on the same wrong clock is still that clock.
        val later = timeline.place(ringRecord(28_905, five)) { 0.0 }
        assertTrue(later.newRun)
        assertEquals(28_905.4 + offset, later.startedAt, 1e-9)
        assertEquals(2, timeline.untrustedRecords)
        assertEquals(0, timeline.estimatedRecords)
    }

    @Test
    fun `a stamp before the ring was last drained is stale from the first record`() {
        // No record from before the reboot, so no backward step: but the ring was empty at 09:00
        // (the last link), and nothing real is stamped before that.
        val offset = 10.0 * 3600
        val timeline = OmiOfflineTimeline(clockOffset = offset, notBefore = 32_400.0)
        val first = timeline.place(ringRecord(28_805, five)) { 0.0 }
        assertEquals(28_805.4 + offset, first.startedAt, 1e-9)
        assertEquals(1, timeline.untrustedRecords)

        // A record stamped after the drain is real time and stays put.
        val fresh = OmiOfflineTimeline(clockOffset = offset, notBefore = 32_400.0)
        val real = fresh.place(ringRecord(32_500, five)) { 0.0 }
        assertEquals(32_500.4, real.startedAt, 1e-9)
        assertEquals(0, fresh.untrustedRecords)
    }

    @Test
    fun `a stale run without an offset keeps its stamps and is counted`() {
        val timeline = OmiOfflineTimeline()
        timeline.place(ringRecord(36_000, five)) { 0.0 }
        val stale = timeline.place(ringRecord(28_805, five)) { 0.0 }
        assertEquals(28_805.4, stale.startedAt, 1e-9)
        assertEquals(1, timeline.untrustedRecords)
    }

    @Test
    fun `a stale run is never moved into the future`() {
        val timeline = OmiOfflineTimeline(clockOffset = 50_000.0)
        timeline.place(ringRecord(36_000, five), latest = 40_000.0) { 0.0 }
        val stale = timeline.place(ringRecord(28_805, five), latest = 40_000.0) { 0.0 }
        assertEquals(28_805.4, stale.startedAt, 1e-9)
    }

    @Test
    fun `the sync dates a restored clock run by the offset`() {
        val h = Harness()
        h.clockOffset = 11.0 * 3600
        val (morning, _) = makeRecords(10, 1_760_036_000)
        val (evening, _) = makeRecords(10, 1_760_028_805, seed = 3)
        h.clock = 1_760_036_000.0 + 11 * 3600
        h.sync.start()
        h.sync.handle(info(0uL, 20uL))
        h.deliver(morning + evening, start = 0uL)
        assertEquals("two runs, two chunks", 2, h.chunks.size)
        assertEquals(1_760_036_000.0, h.chunks[0].startedAt, 1.0)
        assertEquals(1_760_028_805.0 + 11 * 3600, h.chunks[1].startedAt, 1.0)
        assertEquals(10, h.sync.untrustedClockRecords)
    }

    // -- Ends and edges of a transfer -----------------------------------------------------------

    @Test
    fun `legacy advance is benign whatever the pendant answers`() {
        for (status in listOf(OmiStorage.STATUS_SEQ_OUT_OF_RANGE, OmiStorage.STATUS_NOT_READY)) {
            val h = Harness()
            val (records, _) = makeRecords(10, 1_760_000_000)
            h.sync.start()
            h.sync.handle(info(0uL, 20uL))
            h.deliver(records, start = 0uL, next = 10uL)
            assertBytes(OmiStorage.advanceCommand(10uL), h.sent.last())
            h.sync.handle(StorageFixtures.ack(status))
            assertBytes(
                OmiStorage.readCommand(10uL, 10),
                h.sent.last(),
                "an advance is never a reason to stop (status $status)",
            )
        }
    }

    @Test
    fun `a done or data from an older transfer is not this window`() {
        // A killed process's READ was still streaming: its tail and its DONE can arrive after our
        // READ, before our READ_BEGIN.
        val h = Harness()
        val (old, _) = makeRecords(3, 1_759_000_000)
        val (records, _) = makeRecords(10, 1_760_000_000)
        h.sync.start()
        h.sync.handle(info(0uL, 10uL))
        val sentBefore = h.sent.size
        for (note in StorageFixtures.dataNotifications(old)) h.sync.handle(note)
        h.sync.handle(StorageFixtures.done(next = 3uL))
        assertEquals("a stray DONE must not end the window", PendantSyncPhase.Reading, h.sync.phase)
        assertEquals("and must not provoke a STOP", sentBefore, h.sent.size)
        // Half a record of the old stream in the reassembler must not shift ours.
        h.sync.handle(b(0x03) + ByteArray(100) { 7 })
        h.deliver(records, start = 0uL)
        assertSame(ringRecords(records).flatMap { it.frames }, h.chunks.flatMap { it.packets })
        assertBytes(OmiStorage.advanceCommand(10uL), h.sent.last())
    }

    @Test
    fun `a sync opens by stopping a transfer left running`() {
        val h = Harness()
        h.sync.start()
        assertSame(listOf(OmiStorage.stopCommand(), OmiStorage.infoCommand()), h.sent)
        h.sync.handle(StorageFixtures.ack(0))
        assertEquals("the STOP's own ACK is not a refusal", PendantSyncPhase.AskingInfo, h.sync.phase)
    }

    @Test
    fun `a pause stops a running sync and keeps what arrived`() {
        val h = Harness()
        val (records, _) = makeRecords(20, 1_760_000_000)
        h.sync.start()
        h.sync.handle(info(0uL, 20uL))
        h.sync.handle(StorageFixtures.readBegin(0uL, 20))
        val notes = StorageFixtures.dataNotifications(records)
        for (note in notes.take(notes.size / 2)) h.sync.handle(note)
        h.sync.pause()
        assertEquals(PendantSyncPhase.Stopped(PendantSyncStopReason.Paused), h.sync.phase)
        assertBytes(OmiStorage.stopCommand(), h.sent.last(), "the READ in flight is stopped")
        assertFalse("what arrived is kept", h.chunks.isEmpty())
        val sentAfter = h.sent.size
        h.sync.handle(StorageFixtures.done(next = 20uL))
        assertEquals("nothing more is asked of the pendant", sentAfter, h.sent.size)
    }

    // -- The clock write ------------------------------------------------------------------------

    private val clockNow = 1_794_657_600.0

    @Test
    fun `an unset rtc always gets the clock`() {
        // deviceTime is null both when the read was short and when the pendant answered 0 — "my
        // RTC is unset", which records NOTHING offline (sd_card.c:680).
        assertTrue(OmiStorage.needsClockWrite(null, clockNow))
        assertNull(OmiStorage.deviceTime(b(0, 0, 0, 0)))
    }

    @Test
    fun `a clock that is already right is not rewritten`() {
        assertFalse(OmiStorage.needsClockWrite(clockNow.toLong(), clockNow))
        assertFalse(OmiStorage.needsClockWrite(clockNow.toLong() - 1, clockNow))
    }

    @Test
    fun `real drift is written`() {
        assertTrue(OmiStorage.needsClockWrite(clockNow.toLong() - 5, clockNow))
        // Behind as well as ahead: the sign of the drift decides nothing.
        assertTrue(OmiStorage.needsClockWrite(clockNow.toLong() + 120, clockNow))
        // An era apart (a unit that rebooted into 1970) is always written.
        assertTrue(OmiStorage.needsClockWrite(1, clockNow))
    }

    @Test
    fun `the tolerance is two seconds and says why`() {
        // One stamp dates a whole 30-minute file on fw 3.0.19, so a second either way changes
        // nothing that can be measured.
        assertEquals(2.0, OmiStorage.CLOCK_DRIFT_TOLERANCE_S, 0.0)
    }

    // -- A pendant that speaks the file dialect, handed to the ring engine anyway -----------------
    //
    // fw 3.0.19 is routed to PendantFileSync by OmiStorageDialect, so this machine never meets it.
    // These pin the second defence, the one that holds even if the first is ever wrong: nothing the
    // file firmware says can decode as a ring INFO (opcode 0x02 and at least 31 bytes, while a
    // two-file list is 17), so the sync never leaves its INFO wait and never writes anything but
    // the STOP and INFO it opened with. ⚠️ There 0x12 is DELETE_FILE.

    private fun fileList(count: Int, firstStamp: Long): ByteArray {
        var bytes = byteArrayOf(count.toByte())
        for (index in 0 until count) {
            bytes += be32((firstStamp + index) and 0xFFFF_FFFFL)
            bytes += be32(44_400)
        }
        return bytes
    }

    private fun ringSyncOnly(clock: () -> Double): Pair<PendantOfflineSync, () -> List<ByteArray>> {
        val sent = mutableListOf<ByteArray>()
        val sync = PendantOfflineSync(
            send = { sent.add(it) },
            persist = {
                fail("nothing may arrive to persist")
                true
            },
            room = { Int.MAX_VALUE },
            now = clock,
        )
        return sync to { sent.toList() }
    }

    @Test
    fun `no file list ever leads to a read or a delete`() {
        // Stamps cover a set clock, an unset one, and each first byte the parser treats as an
        // opcode. 50 is the firmware's own ceiling.
        val stamps = longArrayOf(0, 1, 0x0100_0000, 0x0200_0000, 0x0300_0000, 0x0400_0000, 0x0500_0000, 0x6A00_0000, 0xFFFF_FFFFL)
        for (count in 0..50) {
            for (stamp in stamps) {
                var time = 1_000.0
                val (sync, sent) = ringSyncOnly { time }
                sync.start()
                sync.handle(b(0)) // STOP's result
                sync.handle(fileList(count, stamp))
                time += PendantOfflineSync.STALL_TIMEOUT + 1
                sync.tick()

                assertSame(listOf(b(0x03), b(0x10)), sent())
                assertFalse("count $count, stamp $stamp", sync.phase.isActive)
            }
        }
    }

    @Test
    fun `its error bytes end the sync without another write`() {
        for (status in listOf(6, 7, 8, 9)) {
            var time = 1_000.0
            val (sync, sent) = ringSyncOnly { time }
            sync.start()
            sync.handle(b(status))
            time += PendantOfflineSync.STALL_TIMEOUT + 1
            sync.tick()
            assertSame(listOf(b(0x03), b(0x10)), sent())
        }
    }

    /** The first defence, named here too: the bridge never builds this machine for that firmware. */
    @Test
    fun `the dialect selector keeps this machine away from that firmware`() {
        assertEquals(OmiStorageDialect.FILES, OmiStorageDialect.forFirmware("3.0.19"))
        assertEquals(OmiStorageDialect.RING, OmiStorageDialect.forFirmware("3.0.21"))
    }

    /**
     * The control: on the firmware this sync was written for, the same two writes do lead to a
     * READ. Without this the tests above would also pass if the sync never read anything from
     * anyone.
     */
    @Test
    fun `a ring info still leads to a read`() {
        val (sync, sent) = ringSyncOnly { 1_000.0 }
        sync.start()
        sync.handle(info(0uL, 14uL))
        assertEquals(3, sent().size)
        assertEquals(0x11, sent().last()[0].toInt())
        assertNotNull(sync.lastInfo)
        assertArrayEquals(OmiStorage.readCommand(0uL, 14), sent().last())
    }
}
