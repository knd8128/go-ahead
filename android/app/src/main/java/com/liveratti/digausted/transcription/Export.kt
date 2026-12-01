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
        chunksOf(c.startMs, c.endMs, chunks)

    /** The chunks that hold any of `[startMs, endMs)`, oldest first. */
    fun chunksOf(startMs: Long, endMs: Long, chunks: List<AudioStore.Stored>): List<AudioStore.Stored> =
        chunks.filter { it.startedAtMs < endMs && it.startedAtMs + it.durationMs > startMs }.sortedBy { it.startedAtMs }

    /**
     * The chunks of several pieces of a selection (each `[start, end)` in epoch ms), one group
     * per piece, oldest first. Pieces that share a chunk become one group, so no audio is
     * written twice.
     */
    fun groups(pieces: List<Pair<Long, Long>>, chunks: List<AudioStore.Stored>): List<List<AudioStore.Stored>> {
        val out = mutableListOf<MutableList<AudioStore.Stored>>()
        for ((start, end) in pieces.sortedBy { it.first }) {
            val own = chunksOf(start, end, chunks)
            if (own.isEmpty()) continue
            val last = out.lastOrNull()
            if (last != null && last.last().startedAtMs >= own.first().startedAtMs) {
                for (c in own) if (last.none { it.startedAtMs == c.startedAtMs }) last += c
            } else {
                out += own.toMutableList()
            }
        }
        return out
    }

    /** Where a group of chunks landed in an exported file: the day's [startMs] plays at [offsetMs]. */
    data class Placed(val startMs: Long, val offsetMs: Long)

    /** Where each group landed; maps a wall-clock instant to the exported audio's own clock. */
    class Joined(val placed: List<Placed>) {
        fun offsetOf(epochMs: Long): Long {
            val p = placed.lastOrNull { it.startMs <= epochMs } ?: placed.firstOrNull() ?: return 0
            return p.offsetMs + (epochMs - p.startMs)
        }
    }

    /**
     * Where [joinOgg] will place each group, from the chunks' recorded lengths, without reading
     * any audio: the text of a selection is timed on the audio file it is exported beside.
     */
    fun layout(groups: List<List<AudioStore.Stored>>): Joined {
        var offset = 0L
        return Joined(groups.filter { it.isNotEmpty() }.map { g ->
            Placed(g.first().startedAtMs, offset).also {
                offset += g.maxOf { it.startedAtMs + it.durationMs } - g.first().startedAtMs
            }
        })
    }

    /** One Ogg Opus file of [chunks] with silence in the holes. The audio starts at the first chunk's start. */
    fun joinOgg(chunks: List<AudioStore.Stored>): ByteArray =
        java.io.ByteArrayOutputStream().also { joinOgg(listOf(chunks), it) }.toByteArray()

    /**
     * One Ogg Opus file of [groups], streamed to [out]: inside a group the holes are filled
     * with silence, so its clock is the day's; between groups nothing is added, so an exported
     * day does not carry hours of silence. Returns where each group landed.
     */
    fun joinOgg(groups: List<List<AudioStore.Stored>>, out: java.io.OutputStream): Joined {
        val start = groups.firstOrNull()?.firstOrNull()?.startedAtMs ?: 0L
        val writer = OggOpus.Writer(out, serial = (start xor (start ushr 32)).toInt(), comments = listOf("DIGA_USTED_STARTED_AT_MS=$start"))
        val placed = mutableListOf<Placed>()
        for (group in groups) {
            if (group.isEmpty()) continue
            placed += Placed(group.first().startedAtMs, writer.samples48k / 48)
            var clockMs = group.first().startedAtMs
            for (chunk in group) {
                val hole = chunk.startedAtMs - clockMs
                if (hole >= 20) repeat((hole / 20).toInt()) { writer.add(SILENCE_20MS) }
                var heard = 0L
                for (p in OggReader.audioPackets(chunk.file.readBytes())) {
                    writer.add(p)
                    heard += OggOpus.samples48k(p)
                }
                clockMs = chunk.startedAtMs + heard / 48
            }
        }
        writer.finish()
        return Joined(placed)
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

    /** Several conversations, one after the other, separated by a blank line. */
    fun txt(cs: List<Conversation>, zone: ZoneId): String =
        cs.sortedBy { it.startMs }.joinToString("\n") { txt(it, zone) }

    /** SubRip of several conversations, timed on an exported file's own clock. */
    fun srt(cs: List<Conversation>, joined: Joined): String = buildString {
        var i = 0
        for (c in cs.sortedBy { it.startMs }) for (s in c.segments) {
            append(++i).append('\n')
            append(stamp(joined.offsetOf(s.startMs))).append(" --> ").append(stamp(joined.offsetOf(s.endMs))).append('\n')
            append(s.text).append("\n\n")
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

    /** A selection's name: `2026-11-30_1805-2257`, or `2026-11-29_2300_2026-11-30_0115` across days. */
    fun baseName(startMs: Long, endMs: Long, zone: ZoneId): String {
        val full = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm").withZone(zone)
        val day = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(zone)
        val a = Instant.ofEpochMilli(startMs)
        val b = Instant.ofEpochMilli(endMs)
        return if (day.format(a) == day.format(b)) full.format(a) + "-" + DateTimeFormatter.ofPattern("HHmm").withZone(zone).format(b)
        else full.format(a) + "_" + full.format(b)
    }
}
