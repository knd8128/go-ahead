package com.liveratti.digausted.recording

import java.io.ByteArrayOutputStream

/**
 * The pendant's Opus packets as a standard Ogg Opus file (RFC 7845), so a stored
 * chunk is already the export format ADR 0001 promises: it plays in WhatsApp, in
 * Files and in any player, and Android's own MediaExtractor/MediaCodec decode it
 * for transcription. The packets are never re-encoded: the bytes the pendant sent
 * are the bytes in the file.
 *
 * ⚠️ Pre-skip is 0 on purpose. The pendant's encoder lookahead is not known from
 * the firmware source, and a wrong non-zero value would trim real speech; a zero
 * one plays at most a few milliseconds of encoder warm-up.
 */
object OggOpus {
    /** The pendant's input rate (16 kHz mono), recorded in OpusHead for players. */
    const val INPUT_RATE = 16_000

    /** Packets per audio page: 50 × 20 ms = one page per second of audio. */
    const val PACKETS_PER_PAGE = 50

    /**
     * One whole file: OpusHead page, OpusTags page, then the audio pages; the last
     * page carries end-of-stream. [comments] go into OpusTags as `KEY=value`.
     */
    fun write(packets: List<ByteArray>, serial: Int, comments: List<String> = emptyList()): ByteArray {
        val out = ByteArrayOutputStream()
        var sequence = 0
        out.write(page(listOf(head()), granule = 0, serial, sequence++, bos = true, eos = packets.isEmpty()))
        out.write(page(listOf(tags(comments)), granule = 0, serial, sequence++, bos = false, eos = packets.isEmpty()))
        var granule = 0L
        val pages = packets.chunked(PACKETS_PER_PAGE)
        pages.forEachIndexed { i, group ->
            granule += group.sumOf { samples48k(it).toLong() }
            out.write(page(group, granule, serial, sequence++, bos = false, eos = i == pages.lastIndex))
        }
        return out.toByteArray()
    }

    /**
     * The same file as [write], streamed to [out] packet by packet, so a whole day of audio is
     * never held in memory. One page is held back until the next one fills, so the last page
     * written by [finish] can carry end-of-stream.
     */
    class Writer(private val out: java.io.OutputStream, private val serial: Int, comments: List<String> = emptyList()) {
        private var sequence = 0
        private var granule = 0L
        private val group = ArrayList<ByteArray>(PACKETS_PER_PAGE)
        private var held: List<ByteArray>? = null
        private var heldGranule = 0L

        init {
            out.write(page(listOf(head()), granule = 0, serial, sequence++, bos = true, eos = false))
            out.write(page(listOf(tags(comments)), granule = 0, serial, sequence++, bos = false, eos = false))
        }

        /** Audio written so far, in 48 kHz samples. */
        val samples48k: Long get() = granule

        fun add(packet: ByteArray) {
            group += packet
            granule += samples48k(packet)
            if (group.size == PACKETS_PER_PAGE) {
                flushHeld(eos = false)
                held = ArrayList(group)
                heldGranule = granule
                group.clear()
            }
        }

        /** Writes what is left with end-of-stream on the last page. */
        fun finish() {
            if (group.isEmpty()) {
                if (held != null) flushHeld(eos = true)
                else out.write(page(emptyList(), granule = 0, serial, sequence++, bos = false, eos = true))
                return
            }
            flushHeld(eos = false)
            out.write(page(group, granule, serial, sequence++, bos = false, eos = true))
            group.clear()
        }

        private fun flushHeld(eos: Boolean) {
            held?.let { out.write(page(it, heldGranule, serial, sequence++, bos = false, eos = eos)) }
            held = null
        }
    }

    /** RFC 7845 §5.1, mono, channel mapping family 0. */
    fun head(preSkip: Int = 0): ByteArray = ByteArrayOutputStream().apply {
        write("OpusHead".toByteArray(Charsets.US_ASCII))
        write(1) // version
        write(1) // channels
        le16(preSkip)
        le32(INPUT_RATE)
        le16(0) // output gain
        write(0) // mapping family
    }.toByteArray()

    /** RFC 7845 §5.2. */
    fun tags(comments: List<String>): ByteArray = ByteArrayOutputStream().apply {
        val vendor = "Go Ahead".toByteArray(Charsets.UTF_8)
        write("OpusTags".toByteArray(Charsets.US_ASCII))
        le32(vendor.size)
        write(vendor)
        le32(comments.size)
        for (c in comments) {
            val b = c.toByteArray(Charsets.UTF_8)
            le32(b.size)
            write(b)
        }
    }.toByteArray()

    /**
     * Duration of one Opus packet in 48 kHz samples, read from its TOC byte
     * (RFC 6716 §3.1) rather than assumed: the granule positions are what players
     * and the transcriber trust for time. An unreadable packet counts as 0.
     */
    fun samples48k(packet: ByteArray): Int {
        if (packet.isEmpty()) return 0
        val toc = packet[0].toInt() and 0xFF
        val config = toc shr 3
        val frame = when {
            config < 12 -> intArrayOf(480, 960, 1920, 2880)[config and 3] // SILK: 10/20/40/60 ms
            config < 16 -> intArrayOf(480, 960)[config and 1] // hybrid: 10/20 ms
            else -> intArrayOf(120, 240, 480, 960)[config and 3] // CELT: 2.5/5/10/20 ms
        }
        val frames = when (toc and 3) {
            0 -> 1
            1, 2 -> 2
            else -> if (packet.size < 2) 0 else packet[1].toInt() and 0x3F
        }
        return frame * frames
    }

    /** One Ogg page holding whole packets only (no packet spans pages). */
    fun page(packets: List<ByteArray>, granule: Long, serial: Int, sequence: Int, bos: Boolean, eos: Boolean): ByteArray {
        val lacing = ByteArrayOutputStream()
        for (p in packets) {
            var left = p.size
            while (left >= 255) { lacing.write(255); left -= 255 }
            lacing.write(left)
        }
        val segments = lacing.toByteArray()
        require(segments.size <= 255) { "too many segments for one page: ${segments.size}" }
        val header = ByteArrayOutputStream().apply {
            write("OggS".toByteArray(Charsets.US_ASCII))
            write(0) // version
            write((if (bos) 0x02 else 0) or (if (eos) 0x04 else 0))
            le64(granule)
            le32(serial)
            le32(sequence)
            le32(0) // CRC, filled below
            write(segments.size)
            write(segments)
        }.toByteArray()
        val body = ByteArrayOutputStream().apply { packets.forEach { write(it) } }.toByteArray()
        val whole = header + body
        val crc = crc(whole)
        whole[22] = (crc and 0xFF).toByte()
        whole[23] = ((crc ushr 8) and 0xFF).toByte()
        whole[24] = ((crc ushr 16) and 0xFF).toByte()
        whole[25] = ((crc ushr 24) and 0xFF).toByte()
        return whole
    }

    private val table = IntArray(256) { i ->
        var r = i shl 24
        repeat(8) { r = if (r and 0x80000000.toInt() != 0) (r shl 1) xor 0x04C11DB7 else r shl 1 }
        r
    }

    /** Ogg's CRC-32: polynomial 0x04C11DB7, initial 0, not reflected. */
    fun crc(bytes: ByteArray): Int {
        var c = 0
        for (b in bytes) c = (c shl 8) xor table[((c ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
        return c
    }

    private fun ByteArrayOutputStream.le16(v: Int) { write(v and 0xFF); write((v shr 8) and 0xFF) }
    private fun ByteArrayOutputStream.le32(v: Int) { for (s in 0 until 32 step 8) write((v shr s) and 0xFF) }
    private fun ByteArrayOutputStream.le64(v: Long) { for (s in 0 until 64 step 8) write(((v shr s) and 0xFF).toInt()) }
}
