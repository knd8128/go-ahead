package com.liveratti.digausted

import com.liveratti.digausted.pendant.ChunkCutter
import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.recording.OggOpus
import com.liveratti.digausted.recording.OggReader
import com.liveratti.digausted.transcription.Conversation
import com.liveratti.digausted.transcription.Conversations
import com.liveratti.digausted.transcription.Export
import com.liveratti.digausted.transcription.PcmSource
import com.liveratti.digausted.transcription.Resampler
import com.liveratti.digausted.transcription.Segment
import com.liveratti.digausted.transcription.SpeechEngine
import com.liveratti.digausted.transcription.SpeechGate
import com.liveratti.digausted.transcription.TranscriptStore
import com.liveratti.digausted.transcription.Transcriber
import com.liveratti.digausted.transcription.Untranscribed
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2 (ADR 0004) without a phone: the transcript log and its cursor, the pipeline's runs,
 * resume and open tail (with a fake speech gate and recognizer), conversations, search, export
 * and the resampler. The real decoder, Silero and Parakeet are checked on a device.
 */
class TranscriptionTest {
    private val utc = ZoneId.of("UTC")
    private fun tmp(): File = Files.createTempDirectory("digausted").toFile().apply { deleteOnExit() }

    /** 2026-11-30 10:00:00 UTC. */
    private val t0 = 1_796_032_800_000L

    private fun celt20(): ByteArray = ByteArray(40).also { it[0] = (31 shl 3).toByte() }

    /** A store holding 30 s chunks starting at each of [startsMs]. */
    private fun store(vararg startsMs: Long): AudioStore = AudioStore(tmp()) { utc }.apply {
        for (s in startsMs) assertTrue(file(ChunkCutter.Chunk(s / 1000.0, List(1500) { celt20() })))
    }

    /** PCM where speech (1.0) fills [speech] wall-clock intervals and silence (0.0) the rest. */
    private fun pcm(vararg speech: LongRange) = PcmSource { file ->
        val (start, length) = AudioStore.parse(file.name)!!
        FloatArray((length * 16).toInt()) { i -> if (speech.any { (start + i / 16) in it }) 1f else 0f }
    }

    /** Cuts speech regions closed by 400 ms of silence, like Silero's min-silence setting. */
    private class FakeGate : SpeechGate {
        private var pos = 0L
        private var start = -1L
        private var last = -1L
        private val cuts = ArrayDeque<SpeechGate.Cut>()

        override fun accept(samples: FloatArray) {
            for (v in samples) {
                if (v > 0.5f) {
                    if (start < 0) start = pos
                    last = pos
                } else if (start >= 0 && pos - last >= 6400) {
                    close()
                }
                pos++
            }
        }

        private fun close() {
            cuts += SpeechGate.Cut(start, FloatArray((last - start + 1).toInt()) { 1f })
            start = -1
        }

        override fun inSpeech() = start >= 0
        override fun flush() { if (start >= 0) close() }
        override fun poll() = cuts.removeFirstOrNull()
        override fun release() {}
    }

    /** Says how many seconds of speech it heard, so a split or a duplicate shows in the text. */
    private val engine = object : SpeechEngine {
        var calls = 0
        override fun text(samples: FloatArray): String {
            calls++
            return "${samples.size / 16_000}s"
        }
    }

    private fun transcriber(audio: AudioStore, store: TranscriptStore, pcm: PcmSource, now: Long = Long.MAX_VALUE / 2) =
        Transcriber(audio, store, pcm, { FakeGate() }, engine, now = { now })

    // -- the log -------------------------------------------------------------------------

    @Test
    fun `segments append and survive a torn last line, and the cursor is the later of file and last segment`() {
        val root = tmp()
        val store = TranscriptStore(root)
        store.append("2026-11-30", Segment(1_000, 2_000, "hola"))
        store.advance("2026-11-30", 5_000)
        store.append("2026-11-30", Segment(6_000, 7_000, "qué tal"))
        File(root, "2026-11-30.jsonl").appendText("{\"s\":8000,\"e\"")
        val fresh = TranscriptStore(root)
        assertEquals(listOf("hola", "qué tal"), fresh.segments("2026-11-30").map { it.text })
        assertEquals(7_000L, fresh.cursor("2026-11-30"))
        fresh.advance("2026-11-30", 3_000) // never backwards
        assertEquals(7_000L, TranscriptStore(root).cursor("2026-11-30"))
    }

    // -- the pipeline --------------------------------------------------------------------

    @Test
    fun `chunks with no hole are one run, a hole starts another`() {
        val audio = store(t0, t0 + 30_000, t0 + 60_000, t0 + 600_000)
        val runs = Transcriber.runs(audio.chunks("2026-11-30"))
        assertEquals(listOf(3, 1), runs.map { it.size })
    }

    @Test
    fun `speech that crosses a chunk boundary is one segment at its wall-clock time`() {
        val audio = store(t0, t0 + 30_000, t0 + 60_000)
        val transcripts = TranscriptStore(tmp())
        val done = transcriber(audio, transcripts, pcm((t0 + 25_000)..(t0 + 37_000))).run({ false }) { _, _ -> }
        assertTrue(done)
        val s = transcripts.segments("2026-11-30").single()
        assertEquals("12s", s.text)
        assertEquals(t0 + 25_000, s.startMs)
        assertEquals(t0 + 90_000, transcripts.cursor("2026-11-30"))
        assertEquals(0L, transcriber(audio, transcripts, pcm()).pendingMs("2026-11-30"))
    }

    @Test
    fun `a run stopped midway resumes without losing or repeating a segment`() {
        val starts = LongArray(6) { t0 + it * 30_000L }
        val speech = arrayOf((t0 + 5_000)..(t0 + 8_000), (t0 + 70_000)..(t0 + 75_000), (t0 + 140_000)..(t0 + 150_000))
        val whole = TranscriptStore(tmp())
        transcriber(store(*starts), whole, pcm(*speech)).run({ false }) { _, _ -> }

        val audio = store(*starts)
        val parts = TranscriptStore(tmp())
        var steps = 0
        val first = transcriber(audio, parts, pcm(*speech)).run({ ++steps > 3 }) { _, _ -> }
        assertFalse(first)
        assertTrue(transcriber(audio, parts, pcm(*speech)).run({ false }) { _, _ -> })
        assertEquals(whole.segments("2026-11-30"), parts.segments("2026-11-30"))
        assertEquals(listOf("3s", "5s", "10s"), parts.segments("2026-11-30").map { it.text })
    }

    @Test
    fun `the open tail waits for its speech to finish instead of cutting a sentence`() {
        val audio = store(t0, t0 + 30_000)
        val transcripts = TranscriptStore(tmp())
        // Recording is still going: the last chunk ended a moment ago, mid-sentence.
        transcriber(audio, transcripts, pcm((t0 + 50_000)..(t0 + 70_000)), now = t0 + 61_000).run({ false }) { _, _ -> }
        assertTrue(transcripts.segments("2026-11-30").isEmpty())
        assertTrue(transcripts.cursor("2026-11-30") <= t0 + 50_000)
        // Later, the rest of the sentence was recorded and the run is closed.
        assertTrue(audio.file(ChunkCutter.Chunk((t0 + 60_000) / 1000.0, List(1500) { celt20() })))
        transcriber(audio, transcripts, pcm((t0 + 50_000)..(t0 + 70_000)), now = t0 + 3_600_000).run({ false }) { _, _ -> }
        assertEquals(listOf("20s"), transcripts.segments("2026-11-30").map { it.text })
    }

    // -- conversations and search --------------------------------------------------------

    @Test
    fun `conversations split on three minutes of silence and on a double tap`() {
        val segs = listOf(
            Segment(0, 10_000, "a"), Segment(60_000, 70_000, "b"), // 50 s apart: same
            Segment(70_000 + 180_000, 260_000, "c"), // 3 min of silence: new
            Segment(265_000, 270_000, "d"), // tap at 262 s, while c was said and before d: new
        )
        val c = Conversations.of(segs, ends = listOf(262_000))
        assertEquals(listOf("a b", "c", "d"), c.map { it.text })
    }

    @Test
    fun `search ignores case and accents`() {
        assertTrue(Conversations.matches("Le pusieron una Canción", "cancion"))
        assertTrue(Conversations.matches("la ferretería", "FERRETERIA"))
        assertFalse(Conversations.matches("algo", " "))
    }

    // -- export --------------------------------------------------------------------------

    @Test
    fun `srt is timed from the exported audio's start and txt carries clock times`() {
        val c = Conversation(listOf(Segment(t0 + 5_250, t0 + 8_000, "Hola."), Segment(t0 + 3_725_000, t0 + 3_726_500, "Adiós.")))
        assertEquals(
            "1\n00:00:05,250 --> 00:00:08,000\nHola.\n\n2\n01:02:05,000 --> 01:02:06,500\nAdiós.\n\n",
            Export.srt(c, audioStartMs = t0),
        )
        assertEquals("2026-11-30 10:00–11:02\n\n10:00:05  Hola.\n11:02:05  Adiós.\n", Export.txt(c, utc))
        assertEquals("2026-11-30_1000", Export.baseName(c, utc))
    }

    @Test
    fun `the exported audio is one Ogg with silence in the holes, so its clock is the day's`() {
        val audio = store(t0, t0 + 30_000, t0 + 90_000) // a 30 s hole before the third chunk
        val c = Conversation(listOf(Segment(t0 + 1_000, t0 + 100_000, "x")))
        val chunks = Export.chunksOf(c, audio.chunks("2026-11-30"))
        assertEquals(3, chunks.size)
        val bytes = Export.joinOgg(chunks)
        val pages = OggReader.pages(bytes)
        assertEquals(120_000L * 48, pages.last().granule) // 120 s of audio from the first chunk's start
        assertEquals(3 * 1500 + 1500, OggReader.audioPackets(bytes).size)
        assertEquals(1500, OggReader.audioPackets(bytes).count { it.contentEquals(Export.SILENCE_20MS) })
        assertEquals(960, OggOpus.samples48k(Export.SILENCE_20MS))
    }

    @Test
    fun `audio not transcribed yet is grouped after the cursor, by holes and double taps`() {
        val m = 60_000L
        val chunks = listOf(t0 to 30_000L, t0 + 30_000 to 30_000L, t0 + 10 * m to 30_000L, t0 + 10 * m + 30_000 to 30_000L, t0 + 11 * m to 30_000L)
        // Cursor halfway through the second chunk; a 9 min hole; a double tap during the fourth chunk.
        val u = Conversations.untranscribed(chunks, cursorMs = t0 + 45_000, ends = listOf(t0 + 10 * m + 59_000))
        assertEquals(
            listOf(Untranscribed(t0 + 45_000, t0 + 60_000), Untranscribed(t0 + 10 * m, t0 + 11 * m), Untranscribed(t0 + 11 * m, t0 + 11 * m + 30_000)),
            u,
        )
        assertTrue(Conversations.untranscribed(chunks, cursorMs = t0 + 12 * m, ends = emptyList()).isEmpty())
    }

    @Test
    fun `a selection is one Ogg with nothing between its pieces, and its srt follows that clock`() {
        val m = 60_000L
        val audio = store(t0, t0 + 30_000, t0 + 10 * m, t0 + 10 * m + 60_000) // 30 s hole inside the second piece
        val a = Conversation(listOf(Segment(t0 + 1_000, t0 + 2_000, "Uno."), Segment(t0 + 50_000, t0 + 52_000, "Dos.")))
        val b = Conversation(listOf(Segment(t0 + 10 * m + 1_000, t0 + 10 * m + 2_000, "Tres."), Segment(t0 + 10 * m + 70_000, t0 + 10 * m + 71_000, "Cuatro.")))
        val groups = Export.groups(listOf(b.startMs to b.endMs, a.startMs to a.endMs), audio.chunks("2026-11-30"))
        assertEquals(listOf(2, 2), groups.map { it.size })
        val out = java.io.ByteArrayOutputStream()
        val joined = Export.joinOgg(groups, out)
        assertEquals(listOf(Export.Placed(t0, 0), Export.Placed(t0 + 10 * m, 60_000)), joined.placed)
        assertEquals(joined.placed, Export.layout(groups).placed)
        val bytes = out.toByteArray()
        assertEquals((60_000L + 90_000) * 48, OggReader.pages(bytes).last().granule)
        assertEquals(1500, OggReader.audioPackets(bytes).count { it.contentEquals(Export.SILENCE_20MS) })
        assertEquals(
            "1\n00:00:01,000 --> 00:00:02,000\nUno.\n\n2\n00:00:50,000 --> 00:00:52,000\nDos.\n\n3\n00:01:01,000 --> 00:01:02,000\nTres.\n\n4\n00:02:10,000 --> 00:02:11,000\nCuatro.\n\n",
            Export.srt(listOf(b, a), joined),
        )
        assertTrue(Export.txt(listOf(b, a), utc).startsWith("2026-11-30 10:00–10:00\n\n10:00:01  Uno.\n10:00:50  Dos.\n\n2026-11-30 10:10–10:11"))
        assertEquals("2026-11-30_1000-1011", Export.baseName(a.startMs, b.endMs, utc))
        // Overlapping pieces share their chunk instead of writing it twice.
        assertEquals(listOf(1), Export.groups(listOf(t0 to t0 + 10_000, t0 + 20_000 to t0 + 25_000), audio.chunks("2026-11-30")).map { it.size })
    }

    @Test
    fun `the streaming Ogg writer makes the same bytes as the whole-file one`() {
        for (n in listOf(1, 50, 120)) {
            val packets = List(n) { i -> ByteArray(20 + i % 7).also { it[0] = (31 shl 3).toByte() } }
            val out = java.io.ByteArrayOutputStream()
            OggOpus.Writer(out, serial = 7, comments = listOf("A=1")).apply { packets.forEach { add(it) }; finish() }
            assertTrue("n=$n", OggOpus.write(packets, serial = 7, comments = listOf("A=1")).contentEquals(out.toByteArray()))
        }
    }

    // -- resampler -----------------------------------------------------------------------

    @Test
    fun `48 kHz to 16 kHz keeps speech-band tones and removes what would alias`() {
        fun tone(hz: Double) = FloatArray(48_000) { sin(2 * PI * hz * it / 48_000).toFloat() * 0.5f }
        fun peak(x: FloatArray) = x.drop(200).dropLast(200).maxOf { abs(it) }
        val speech = Resampler.to16k(tone(1_000.0), 48_000)
        assertEquals(16_000, speech.size)
        assertEquals(0.5f, peak(speech), 0.02f)
        assertTrue(peak(Resampler.to16k(tone(12_000.0), 48_000)) < 0.01f)
        assertEquals(16_000, Resampler.to16k(FloatArray(44_100), 44_100).size)
    }
}
