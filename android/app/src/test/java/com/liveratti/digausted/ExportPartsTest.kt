package com.liveratti.digausted

import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.transcription.Conversation
import com.liveratti.digausted.transcription.Export
import com.liveratti.digausted.transcription.Segment
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An export that would be too big or too long for what the user feeds it to comes out as
 * several files (asked for on 2026-12-01: no Ogg over 50 MB or longer than 9 h). The cut falls
 * between chunks and every chunk is written exactly once.
 */
class ExportPartsTest {
    private val dir: File = Files.createTempDirectory("digausted-parts").toFile().apply { deleteOnExit() }

    /** 2026-11-30 10:00:00 UTC. */
    private val t0 = 1_796_032_800_000L

    private var made = 0

    /** A chunk of [durationMs] starting at [startMs], weighing [bytes] on disk. */
    private fun chunk(startMs: Long, durationMs: Long = 30_000, bytes: Int = 1_000): AudioStore.Stored {
        val file = File(dir, "chunk-${made++}.ogg").apply { writeBytes(ByteArray(bytes)) }
        return AudioStore.Stored(file, startMs, durationMs)
    }

    private fun flat(parts: List<List<List<AudioStore.Stored>>>): List<File> =
        parts.flatten().flatten().map { it.file }

    @Test
    fun `an export inside the limits stays one file`() {
        val groups = listOf(listOf(chunk(t0), chunk(t0 + 30_000)), listOf(chunk(t0 + 600_000)))
        val parts = Export.parts(groups)
        assertEquals(1, parts.size)
        assertEquals(groups, parts.single())
    }

    @Test
    fun `the cut falls between chunks and loses none of them`() {
        val group = (0 until 6).map { chunk(t0 + it * 30_000L, bytes = 1_000) }
        val parts = Export.parts(listOf(group), Export.Limits(maxBytes = 2_500, maxMs = Long.MAX_VALUE))
        assertEquals(3, parts.size)
        parts.forEach { part -> assertTrue(part.flatten().sumOf { it.file.length() } <= 2_500) }
        assertEquals(group.map { it.file }, flat(parts))
    }

    @Test
    fun `a part never holds more audio than the time limit`() {
        val group = (0 until 5).map { chunk(t0 + it * 30_000L) }
        val parts = Export.parts(listOf(group), Export.Limits(maxBytes = Long.MAX_VALUE, maxMs = 60_000))
        assertEquals(3, parts.size)
        assertEquals(listOf(2, 2, 1), parts.map { it.flatten().size })
    }

    @Test
    fun `the silence a hole becomes counts towards the time limit`() {
        // 0–30 s and 60–90 s in one conversation: the file holds 90 s, not 60 s of audio.
        val group = listOf(chunk(t0), chunk(t0 + 60_000))
        assertEquals(1, Export.parts(listOf(group), Export.Limits(maxMs = 100_000)).size)
        assertEquals(2, Export.parts(listOf(group), Export.Limits(maxMs = 80_000)).size)
    }

    @Test
    fun `a chunk bigger than the limit still gets a part of its own`() {
        val group = listOf(chunk(t0, bytes = 4_000), chunk(t0 + 30_000, bytes = 4_000))
        val parts = Export.parts(listOf(group), Export.Limits(maxBytes = 1_000))
        assertEquals(2, parts.size)
        assertEquals(group.map { it.file }, flat(parts))
    }

    @Test
    fun `a group that carries on into the next part starts that part's clock`() {
        val group = (0 until 4).map { chunk(t0 + it * 30_000L) }
        val parts = Export.parts(listOf(group), Export.Limits(maxMs = 60_000))
        // Each part is one group again, and its own clock starts at its first chunk.
        assertEquals(1, parts[1].size)
        assertEquals(t0 + 60_000, parts[1].single().first().startedAtMs)
        assertEquals(0L, Export.layout(parts[1]).offsetOf(t0 + 60_000))
    }

    @Test
    fun `the text of a part is only what that part can be heard saying`() {
        val group = (0 until 4).map { chunk(t0 + it * 30_000L) }
        val said = listOf(
            Conversation(
                listOf(
                    Segment(t0 + 1_000, t0 + 5_000, "first"),
                    Segment(t0 + 65_000, t0 + 70_000, "second"),
                ),
            ),
        )
        val parts = Export.parts(listOf(group), Export.Limits(maxMs = 60_000))
        assertEquals(listOf("first"), Export.said(said, parts[0]).flatMap { c -> c.segments.map { it.text } })
        assertEquals(listOf("second"), Export.said(said, parts[1]).flatMap { c -> c.segments.map { it.text } })
    }

    @Test
    fun `the limits are the ones the user's assistant refuses to read past`() {
        assertEquals(50L shl 20, Export.MAX_PART_BYTES)
        assertEquals(9 * 3_600_000L, Export.MAX_PART_MS)
    }
}
