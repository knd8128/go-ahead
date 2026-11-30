package com.liveratti.digausted

import com.liveratti.digausted.pendant.ChunkCutter
import com.liveratti.digausted.pendant.CodecVerdict
import com.liveratti.digausted.pendant.Omi
import com.liveratti.digausted.pendant.OmiButton
import com.liveratti.digausted.pendant.PacketAssembler
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pendant's wire on the Android bridge: the same GATT facts, the
 * same reassembly rules and the same chunk shape as the author's earlier iOS client's
 * assembler and button tests, case for case, so the two
 * bridges cannot drift apart on what a notification means.
 *
 * ⚠️ Byte fixtures from the vendor SOURCE, never from a real unit: what the real
 * pendant does on an Android radio is the first-evening checklist.
 */
class PendantWireTest {

    private fun notification(packet: Int, fragment: Int, vararg payload: Int): ByteArray =
        byteArrayOf((packet and 0xFF).toByte(), ((packet shr 8) and 0xFF).toByte(), fragment.toByte()) +
            payload.map { it.toByte() }.toByteArray()

    private fun bytes(vararg b: Int) = b.map { it.toByte() }.toByteArray()

    private fun List<ByteArray>.flat(): List<List<Byte>> = map { it.toList() }

    // -- the GATT facts --------------------------------------------------------

    @Test
    fun `the uuids and the codec are the firmware's, the same strings the iPhone uses`() {
        assertEquals("19b10000-e8f2-537e-4f6c-d104768a1214", Omi.AUDIO_SERVICE.toString())
        assertEquals("19b10001-e8f2-537e-4f6c-d104768a1214", Omi.AUDIO_DATA.toString())
        assertEquals("19b10002-e8f2-537e-4f6c-d104768a1214", Omi.CODEC.toString())
        assertEquals("0000180f-0000-1000-8000-00805f9b34fb", Omi.BATTERY_SERVICE.toString())
        assertEquals("00002a19-0000-1000-8000-00805f9b34fb", Omi.BATTERY_LEVEL.toString())
        assertEquals("00002902-0000-1000-8000-00805f9b34fb", Omi.CCCD.toString())
        assertEquals("23ba7924-0000-1000-7450-346eac492e92", OmiButton.SERVICE.toString())
        assertEquals("23ba7925-0000-1000-7450-346eac492e92", OmiButton.EVENT.toString())
        assertEquals(21, Omi.OPUS_20MS)
        assertEquals(0.02, Omi.FRAME_SECONDS, 0.0)
    }

    @Test
    fun `only codec 21 is accepted, and every refusal says why in the user's language`() {
        assertEquals(CodecVerdict.Accepted, CodecVerdict.of(bytes(21)))
        // 20 is ALSO Opus, but 10 ms frames: accepting it would break FRAME_SECONDS.
        for (value in listOf(bytes(20), bytes(1), bytes(0))) {
            val verdict = CodecVerdict.of(value)
            assertTrue(verdict is CodecVerdict.Refused)
            assertTrue((verdict as CodecVerdict.Refused).reason.contains("Opus"))
        }
        assertTrue(CodecVerdict.of(ByteArray(0)) is CodecVerdict.Refused)
        assertTrue("a missing codec is never assumed", CodecVerdict.of(null) is CodecVerdict.Refused)
    }

    // -- the assembler, mirrored from PendantAssemblerTests ---------------------

    @Test
    fun `each fragment zero closes the previous frame`() {
        val a = PacketAssembler()
        assertTrue(a.ingest(notification(0, 0, 1, 2)).isEmpty())
        assertEquals(listOf(bytes(1, 2)).flat(), a.ingest(notification(1, 0, 3)).flat())
        assertEquals(listOf(bytes(3)).flat(), a.ingest(notification(2, 0, 4)).flat())
        assertEquals(2, a.framesCompleted)
        assertEquals(0, a.gapEvents)
    }

    @Test
    fun `a fragmented frame reassembles in order`() {
        val a = PacketAssembler()
        assertTrue(a.ingest(notification(10, 0, 1)).isEmpty())
        assertTrue(a.ingest(notification(11, 1, 2)).isEmpty())
        assertTrue(a.ingest(notification(12, 2, 3)).isEmpty())
        assertEquals(listOf(bytes(1, 2, 3)).flat(), a.ingest(notification(13, 0, 9)).flat())
    }

    @Test
    fun `the counter wraps at 0xFFFF without a false gap`() {
        val a = PacketAssembler()
        a.ingest(notification(0xFFFF, 0, 1))
        assertEquals(listOf(bytes(1)).flat(), a.ingest(notification(0, 0, 2)).flat())
        assertEquals(0, a.gapEvents)
        assertEquals(0, a.lostNotifications)
        assertEquals(0, a.reorderedNotifications)
    }

    @Test
    fun `a gap is counted and tears the open frame`() {
        val a = PacketAssembler()
        a.ingest(notification(5, 0, 1))
        a.ingest(notification(6, 1, 2))
        assertTrue("a frame torn by a gap is never emitted", a.ingest(notification(9, 0, 3)).isEmpty())
        assertEquals(1, a.gapEvents)
        assertEquals(2, a.lostNotifications)
        assertEquals(1, a.framesDropped)
        assertEquals(listOf(bytes(3)).flat(), a.ingest(notification(10, 0, 4)).flat())
    }

    @Test
    fun `joining mid frame waits for a frame start and counts the loss once`() {
        val a = PacketAssembler()
        assertTrue(a.ingest(notification(3, 1, 1)).isEmpty())
        assertTrue(a.ingest(notification(4, 2, 2)).isEmpty())
        assertEquals("one torn frame, counted once", 1, a.framesDropped)
        assertTrue(a.ingest(notification(5, 0, 7)).isEmpty())
        assertEquals(listOf(bytes(7)).flat(), a.ingest(notification(6, 0, 8)).flat())
    }

    @Test
    fun `a duplicate notification is reordered, not a 65535 gap, and leaves the open frame whole`() {
        val a = PacketAssembler()
        a.ingest(notification(5, 0, 1))
        a.ingest(notification(6, 1, 2))
        assertTrue(a.ingest(notification(6, 1, 2)).isEmpty())
        assertEquals(1, a.reorderedNotifications)
        assertEquals(0, a.gapEvents)
        assertEquals(0, a.lostNotifications)
        assertEquals(0, a.framesDropped)
        assertEquals(listOf(bytes(1, 2)).flat(), a.ingest(notification(7, 0, 9)).flat())
    }

    @Test
    fun `an old notification is dropped without splicing`() {
        val a = PacketAssembler()
        a.ingest(notification(20, 0, 1))
        assertTrue(a.ingest(notification(15, 1, 8)).isEmpty())
        assertEquals(1, a.reorderedNotifications)
        assertEquals(listOf(bytes(1)).flat(), a.ingest(notification(21, 0, 2)).flat())
        assertEquals(0, a.gapEvents)
    }

    @Test
    fun `flush pending closes the last frame once`() {
        val a = PacketAssembler()
        a.ingest(notification(0, 0, 1))
        a.ingest(notification(1, 1, 2))
        assertArrayEquals(bytes(1, 2), a.flushPending())
        assertNull("a second flush has nothing to close", a.flushPending())
        assertEquals(1, a.framesCompleted)
    }

    @Test
    fun `a resync across the user's mute is not counted as loss`() {
        val a = PacketAssembler()
        a.ingest(notification(100, 0, 1))
        a.resync()
        a.ingest(notification(900, 0, 2))
        assertEquals(0, a.gapEvents)
        assertEquals(0, a.lostNotifications)
    }

    @Test
    fun `a notification too short for the header is counted malformed`() {
        val a = PacketAssembler()
        assertTrue(a.ingest(bytes(0, 1)).isEmpty())
        assertEquals(1, a.malformed)
        assertEquals(0, a.gapEvents)
    }

    // -- the button, mirrored from PendantButtonTests ----------------------------

    @Test
    fun `the firmware codes decode to their events, first int little endian`() {
        assertEquals(OmiButton.Event.SINGLE_TAP, OmiButton.decode(bytes(1, 0, 0, 0, 0, 0, 0, 0)))
        assertEquals(OmiButton.Event.DOUBLE_TAP, OmiButton.decode(bytes(2, 0, 0, 0, 0, 0, 0, 0)))
        assertEquals(OmiButton.Event.RELEASE, OmiButton.decode(bytes(5, 0, 0, 0)))
        assertNull("0x02000000 is not a double tap", OmiButton.decode(bytes(0, 0, 0, 2)))
    }

    @Test
    fun `short or unknown payloads do nothing`() {
        assertNull(OmiButton.decode(bytes(2, 0, 0)))
        assertNull(OmiButton.decode(bytes(9, 0, 0, 0)))
        assertNull(OmiButton.decode(ByteArray(0)))
    }

    // -- cutting frames into chunks ------------------------------------------------

    @Test
    fun `a chunk is stamped when it opens and cut at 1500 frames`() {
        val cutter = ChunkCutter()
        var chunk: ChunkCutter.Chunk? = null
        for (i in 0 until 1500) {
            chunk = cutter.append(bytes(i and 0x7F), now = 1_000.0 + i * 0.02)
            if (i < 1499) assertNull(chunk)
        }
        assertNotNull(chunk)
        assertEquals(1_000.0, chunk!!.startedAt, 1e-9)
        assertEquals(1500, chunk.packets.size)
        assertNull("nothing left in hand", cutter.cut())
    }

    @Test
    fun `a stalled chunk is cut once it is 30 seconds old, never sooner`() {
        val cutter = ChunkCutter()
        cutter.append(bytes(1), now = 50.0)
        assertNull(cutter.cutIfStale(now = 79.9))
        val chunk = cutter.cutIfStale(now = 80.0)
        assertNotNull(chunk)
        assertEquals(1, chunk!!.packets.size)
        assertNull(cutter.cutIfStale(now = 200.0))
    }

    @Test
    fun `even a one-frame tail travels`() {
        val cutter = ChunkCutter()
        cutter.append(bytes(7), now = 10.0)
        val chunk = cutter.cut()
        assertNotNull("a sub-second orphan dropped here would be a silent loss", chunk)
        assertEquals(10.0, chunk!!.startedAt, 0.0)
    }
}
