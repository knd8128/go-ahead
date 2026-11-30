package com.liveratti.digausted

import com.liveratti.digausted.pendant.ChunkCutter
import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.recording.OggOpus
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The local record (ADR 0001): Ogg Opus that real decoders accept, durable files named
 * so a day sums without opening them, and nothing that reaches the network.
 */
class RecordingTest {

    private fun tmp(): File = Files.createTempDirectory("digausted").toFile().apply { deleteOnExit() }

    /** A 20 ms CELT-only mono packet TOC (config 31, code 0) followed by filler. */
    private fun celt20(size: Int = 40): ByteArray = ByteArray(size).also { it[0] = (31 shl 3).toByte() }

    // -- Ogg Opus -------------------------------------------------------------------------

    @Test
    fun `the Ogg CRC is the spec's, checked against a known vector`() {
        // CRC-32/OGG of ASCII "123456789" is 0x89A1897F.
        assertEquals(0x89A1897F.toInt(), OggOpus.crc("123456789".toByteArray()))
    }

    @Test
    fun `packet durations come from the TOC byte`() {
        assertEquals(960, OggOpus.samples48k(celt20()))
        assertEquals(960, OggOpus.samples48k(byteArrayOf((1 shl 3).toByte()))) // SILK 20 ms
        assertEquals(1920, OggOpus.samples48k(byteArrayOf(((31 shl 3) or 1).toByte()))) // two 20 ms frames
        assertEquals(2880, OggOpus.samples48k(byteArrayOf(((31 shl 3) or 3).toByte(), 3))) // code 3, three frames
        assertEquals(0, OggOpus.samples48k(ByteArray(0)))
    }

    @Test
    fun `a file is OpusHead, OpusTags, then pages of whole packets with end of stream last`() {
        val bytes = OggOpus.write(List(120) { celt20() }, serial = 7)
        val pages = OggReader.pages(bytes)
        assertEquals(2 + 3, pages.size) // 120 packets at 50 a page
        assertEquals(0x02, pages.first().flags)
        assertEquals(0x04, pages.last().flags)
        assertEquals("OpusHead", String(pages[0].packets.single().copyOf(8)))
        assertEquals("OpusTags", String(pages[1].packets.single().copyOf(8)))
        assertEquals(120L * 960, pages.last().granule)
        assertEquals(120, pages.drop(2).sumOf { it.packets.size })
    }

    @Test
    fun `ffmpeg decodes our file to the same length as the original`() {
        assumeTrue("ffmpeg not on this machine", File("/opt/homebrew/bin/ffmpeg").canExecute())
        val dir = tmp()
        val source = File(dir, "source.ogg")
        run("/opt/homebrew/bin/ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=16000:duration=3",
            "-ac", "1", "-c:a", "libopus", "-b:a", "24k", "-frame_duration", "20", source.path)
        val packets = OggReader.pages(source.readBytes()).drop(2).flatMap { it.packets }
        val ours = File(dir, "ours.ogg").apply { writeBytes(OggOpus.write(packets, serial = 1)) }
        val wav = File(dir, "ours.wav")
        run("/opt/homebrew/bin/ffmpeg", "-v", "error", "-i", ours.path, "-ar", "16000", wav.path)
        val seconds = (wav.length() - 44) / 2 / 16000.0
        assertEquals(3.0, seconds, 0.03)
    }

    private fun run(vararg cmd: String) {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals("command failed: $out", 0, p.waitFor())
    }

    // -- the store ------------------------------------------------------------------------

    @Test
    fun `a chunk lands as one Ogg file named by start and length, in its local day`() {
        val store = AudioStore(tmp()) { ZoneId.of("America/Mexico_City") }
        // 2026-11-30 23:47 in Mexico City is 2026-12-01 05:47 UTC: the day is the local one.
        val start = 1_796_104_020.0
        assertTrue(store.file(ChunkCutter.Chunk(start, List(1500) { celt20() })))
        assertEquals(listOf("2026-11-30"), store.days())
        val chunk = store.chunks("2026-11-30").single()
        assertEquals(1_796_104_020_000L, chunk.startedAtMs)
        assertEquals(30_000L, chunk.durationMs)
        assertEquals(30_000L, store.recordedMs("2026-11-30"))
        assertFalse("no temp file is left behind", chunk.file.parentFile!!.listFiles()!!.any { it.name.startsWith(".") })
    }

    @Test
    fun `empty and oversized packets are counted, never silently dropped, and survive a relaunch`() {
        val root = tmp()
        val store = AudioStore(root)
        store.file(ChunkCutter.Chunk(1_000.0, listOf(celt20(), ByteArray(0), ByteArray(70_000), celt20())))
        assertEquals(2, store.dropped)
        assertEquals(2, AudioStore(root).dropped)
        assertEquals(40L, store.chunks(store.days().single()).single().durationMs)
    }

    @Test
    fun `a double tap is a conversation end kept in order`() {
        val store = AudioStore(tmp())
        store.endConversation(2_000)
        store.endConversation(1_000)
        assertEquals(listOf(1_000L, 2_000L), store.conversationEnds())
    }

    // -- ADR 0001 walls ---------------------------------------------------------------------

    private val mainSources: String by lazy {
        File("src/main/java").walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
    }

    @Test
    fun `nothing leaves the phone - no network permission and no network code`() {
        val manifest = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL).replace(File("src/main/AndroidManifest.xml").readText(), "")
        assertFalse(manifest.contains("android.permission.INTERNET"))
        for (word in listOf("java.net.", "okhttp", "HttpURLConnection", "Socket(", "firebase", "analytics")) {
            assertFalse("main sources mention $word", mainSources.contains(word, ignoreCase = true))
        }
    }

    @Test
    fun `backups are off, so audio does not leave through the cloud backup either`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:allowBackup=\"false\""))
        assertTrue(File("src/main/res/xml/data_extraction_rules.xml").readText().contains("<cloud-backup>"))
    }
}

/** Just enough of an Ogg reader for the tests: pages, flags, granule, packets. */
object OggReader {
    class Page(val flags: Int, val granule: Long, val packets: List<ByteArray>)

    fun pages(b: ByteArray): List<Page> {
        val out = mutableListOf<Page>()
        var i = 0
        var carry = java.io.ByteArrayOutputStream()
        while (i + 27 <= b.size) {
            check(String(b, i, 4) == "OggS") { "not a page at $i" }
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
                if (l < 255) { packets += carry.toByteArray(); carry = java.io.ByteArrayOutputStream() }
            }
            out += Page(flags, granule, packets)
            i = p
        }
        return out
    }
}
