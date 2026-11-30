package com.liveratti.digausted.recording

import java.io.ByteArrayOutputStream

/**
 * Just enough of an Ogg reader for our own files: pages, their flags and granule, and the
 * packets they carry (a packet may span pages). Used to join a conversation's chunks into one
 * file for export, without decoding anything.
 */
object OggReader {
    class Page(val flags: Int, val granule: Long, val packets: List<ByteArray>)

    fun pages(b: ByteArray): List<Page> {
        val out = mutableListOf<Page>()
        var i = 0
        var carry = ByteArrayOutputStream()
        while (i + 27 <= b.size) {
            check(String(b, i, 4, Charsets.US_ASCII) == "OggS") { "not a page at $i" }
            val flags = b[i + 5].toInt() and 0xFF
            var granule = 0L
            for (k in 0 until 8) granule = granule or ((b[i + 6 + k].toLong() and 0xFF) shl (8 * k))
            val n = b[i + 26].toInt() and 0xFF
            val lacing = (0 until n).map { b[i + 27 + it].toInt() and 0xFF }
            var p = i + 27 + n
            val packets = mutableListOf<ByteArray>()
            for (l in lacing) {
                carry.write(b, p, l)
                p += l
                if (l < 255) { packets += carry.toByteArray(); carry = ByteArrayOutputStream() }
            }
            out += Page(flags, granule, packets)
            i = p
        }
        return out
    }

    /** The audio packets of one Ogg Opus file: everything after OpusHead and OpusTags. */
    fun audioPackets(b: ByteArray): List<ByteArray> = pages(b).flatMap { it.packets }.drop(2)
}
