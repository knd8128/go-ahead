package com.liveratti.digausted

import com.liveratti.digausted.pendant.ChunkCutter
import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.transcription.Conversations
import com.liveratti.digausted.transcription.PcmSource
import com.liveratti.digausted.transcription.SpeechEngine
import com.liveratti.digausted.transcription.SpeechGate
import com.liveratti.digausted.transcription.TranscriptStore
import com.liveratti.digausted.transcription.Transcriber
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0006 on the transcription side: audio the offline sync brings home lands behind the cursor
 * and is still heard, once, without moving the cursor over anything.
 */
class OfflineAudioTest {
    private val utc = ZoneId.of("UTC")
    private val day = "2026-11-30"
    private val t0 = 1_796_032_800_000L // 2026-11-30 10:00:00 UTC
    private val min = 60_000L

    private fun tmp(): File = Files.createTempDirectory("digausted").toFile().apply { deleteOnExit() }
    private fun celt20(): ByteArray = ByteArray(40).also { it[0] = (31 shl 3).toByte() }
    private fun AudioStore.put(startMs: Long) = assertTrue(file(ChunkCutter.Chunk(startMs / 1000.0, List(1500) { celt20() })))

    private fun pcm(vararg speech: LongRange) = PcmSource { file ->
        val (start, length) = AudioStore.parse(file.name)!!
        FloatArray((length * 16).toInt()) { i -> if (speech.any { (start + i / 16) in it }) 1f else 0f }
    }

    /** Speech = 1.0; a cut closes after 400 ms of silence. */
    private class Gate : SpeechGate {
        private var pos = 0L
        private var start = -1L
        private var last = -1L
        private val cuts = ArrayDeque<SpeechGate.Cut>()
        override fun accept(samples: FloatArray) {
            for (v in samples) {
                if (v > 0.5f) {
                    if (start < 0) start = pos
                    last = pos
                } else if (start >= 0 && pos - last >= 6400) close()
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

    private val engine = object : SpeechEngine {
        override fun text(samples: FloatArray): String = "${samples.size / 16_000}s"
    }

    private fun transcriber(audio: AudioStore, t: TranscriptStore, pcm: PcmSource) =
        Transcriber(audio, t, pcm, { Gate() }, engine, now = { Long.MAX_VALUE / 2 })

    @Test
    fun `a late chunk behind the cursor is heard on its own and the cursor stays put`() {
        val audio = AudioStore(tmp()) { utc }
        val t = TranscriptStore(tmp())
        // Live audio 10:00–10:01 and 10:10–10:11, already heard: the cursor is at 10:11.
        listOf(t0, t0 + 30_000, t0 + 10 * min, t0 + 10 * min + 30_000).forEach { audio.put(it) }
        val speech = arrayOf((t0 + 5_000)..(t0 + 15_000), (t0 + 3 * min + 2_000)..(t0 + 3 * min + 9_000))
        assertTrue(transcriber(audio, t, pcm(*speech)).run({ false }) { _, _ -> })
        val cursor = t.cursor(day)
        assertEquals(t0 + 11 * min, cursor)
        assertEquals(1, t.segments(day).size)

        // The sync brings home 10:03–10:04 from the pendant: listed late BEFORE it is filed.
        listOf(t0 + 3 * min, t0 + 3 * min + 30_000).forEach { t.addLate(day, it); audio.put(it) }
        val tr = transcriber(audio, t, pcm(*speech))
        assertEquals(60_000L, tr.pendingMs(day))
        val waiting = Conversations.untranscribed(
            audio.chunks(day).map { it.startedAtMs to it.durationMs }, cursor, emptyList(), late = t.late(day),
        )
        assertEquals(t0 + 3 * min, waiting.single().startMs)

        assertTrue(tr.run({ false }) { _, _ -> })
        val late = t.segments(day).single { it.startMs >= t0 + 3 * min && it.startMs < t0 + 4 * min }
        assertEquals("7s", late.text)
        assertEquals(t0 + 3 * min + 2_000, late.startMs)
        assertEquals("the cursor never moved", cursor, t.cursor(day))
        assertTrue(t.late(day).isEmpty())
        assertEquals(0L, tr.pendingMs(day))

        // Heard once: a second run adds nothing, and a fresh store reads the same.
        assertTrue(tr.run({ false }) { _, _ -> })
        assertEquals(2, TranscriptStore(t.root).segments(day).size)
        assertTrue(TranscriptStore(t.root).late(day).isEmpty())
    }

    @Test
    fun `a late chunk ahead of the cursor is heard in order by the cursor's pass`() {
        val audio = AudioStore(tmp()) { utc }
        val t = TranscriptStore(tmp())
        audio.put(t0)
        t.addLate(day, t0 + 30_000)
        audio.put(t0 + 30_000)
        // Speech across the boundary between the live chunk and the late one: one segment.
        val tr = transcriber(audio, t, pcm((t0 + 25_000)..(t0 + 35_000)))
        assertTrue(tr.run({ false }) { _, _ -> })
        assertEquals("10s", t.segments(day).single().text)
        assertTrue(t.late(day).isEmpty())
        assertEquals(t0 + 60_000, t.cursor(day))
    }

    @Test
    fun `a late entry whose chunk never landed waits, and deleting the day forgets it`() {
        val audio = AudioStore(tmp()) { utc }
        val t = TranscriptStore(tmp())
        audio.put(t0)
        t.advance(day, t0 + 30_000)
        t.addLate(day, t0 - 5 * min) // the write of the chunk itself failed
        assertTrue(transcriber(audio, t, pcm()).run({ false }) { _, _ -> })
        assertEquals(setOf(t0 - 5 * min), TranscriptStore(t.root).late(day))
        t.deleteDay(day)
        assertTrue(TranscriptStore(t.root).late(day).isEmpty())
    }
}
