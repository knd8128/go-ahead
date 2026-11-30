package com.liveratti.digausted.transcription

import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.recording.OggOpus
import com.liveratti.digausted.recording.OggReader
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * What a conversation becomes when the user shares it (ADR 0001): its audio as the pendant's
 * own Opus packets in one Ogg file, and its text as `.txt` and `.srt`. Nothing is re-encoded.
 */
object Export {
    /**
     * Opus silence, one 20 ms CELT frame (TOC 0xF8: config 31, mono, one frame). Fills the
     * holes between a conversation's chunks so the file's clock is the day's clock and the
     * `.srt` lines up with it.
     */
    val SILENCE_20MS = byteArrayOf(0xF8.toByte(), 0xFF.toByte(), 0xFE.toByte())

    /** The chunks that hold any of [c], oldest first. */
    fun chunksOf(c: Conversation, chunks: List<AudioStore.Stored>): List<AudioStore.Stored> =
        chunks.filter { it.startedAtMs < c.endMs && it.startedAtMs + it.durationMs > c.startMs }.sortedBy { it.startedAtMs }

    /** One Ogg Opus file of [chunks] with silence in the holes. The audio starts at the first chunk's start. */
    fun joinOgg(chunks: List<AudioStore.Stored>): ByteArray {
        val packets = mutableListOf<ByteArray>()
        var clockMs = chunks.firstOrNull()?.startedAtMs ?: 0L
        for (chunk in chunks) {
            val hole = chunk.startedAtMs - clockMs
            if (hole >= 20) repeat((hole / 20).toInt()) { packets += SILENCE_20MS }
            val own = OggReader.audioPackets(chunk.file.readBytes())
            packets += own
            clockMs = chunk.startedAtMs + own.sumOf { OggOpus.samples48k(it).toLong() } / 48
        }
        val start = chunks.firstOrNull()?.startedAtMs ?: 0L
        return OggOpus.write(packets, serial = (start xor (start ushr 32)).toInt(), comments = listOf("DIGA_USTED_STARTED_AT_MS=$start"))
    }

    /** Plain text: a header with the date and times, then one line per segment with its clock time. */
    fun txt(c: Conversation, zone: ZoneId): String {
        val day = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(zone)
        val hm = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
        val hms = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(zone)
        val at = { ms: Long -> Instant.ofEpochMilli(ms) }
        return buildString {
            append(day.format(at(c.startMs))).append(' ').append(hm.format(at(c.startMs))).append('–').append(hm.format(at(c.endMs))).append("\n\n")
            for (s in c.segments) append(hms.format(at(s.startMs))).append("  ").append(s.text).append('\n')
        }
    }

    /** SubRip, timed from [audioStartMs] (the exported audio's first sample). */
    fun srt(c: Conversation, audioStartMs: Long): String = buildString {
        c.segments.forEachIndexed { i, s ->
            append(i + 1).append('\n')
            append(stamp(s.startMs - audioStartMs)).append(" --> ").append(stamp(s.endMs - audioStartMs)).append('\n')
            append(s.text).append("\n\n")
        }
    }

    private fun stamp(ms: Long): String {
        val t = ms.coerceAtLeast(0)
        return String.format("%02d:%02d:%02d,%03d", t / 3_600_000, t / 60_000 % 60, t / 1000 % 60, t % 1000)
    }

    /** A file name without a colon, which some apps refuse: `2026-11-30_1805`. */
    fun baseName(c: Conversation, zone: ZoneId): String =
        DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm").withZone(zone).format(Instant.ofEpochMilli(c.startMs))
}
