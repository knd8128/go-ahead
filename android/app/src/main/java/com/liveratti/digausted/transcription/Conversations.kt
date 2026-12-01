package com.liveratti.digausted.transcription

/** A conversation is read from the segments, never stored (ADR 0004). */
data class Conversation(val segments: List<Segment>) {
    val startMs: Long get() = segments.first().startMs
    val endMs: Long get() = segments.last().endMs
    val durationMs: Long get() = endMs - startMs
    val text: String get() = segments.joinToString(" ") { it.text }
}

/**
 * Recorded audio the transcriber has not reached yet, grouped the way conversations are (a
 * double tap or [Conversations.SILENCE_SPLIT_MS] without audio ends one). It can be listened to
 * and exported before it has any text.
 */
data class Untranscribed(val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = endMs - startMs
}

object Conversations {
    /** This much silence between two segments ends a conversation. */
    const val SILENCE_SPLIT_MS = 3 * 60_000L

    /** Silence inside a conversation shown as its own line, «[no speech · 1 min 20 s]». */
    const val SHOWN_GAP_MS = 30_000L

    /**
     * Splits a day's segments where the user double-tapped the pendant ([ends], epoch ms) or
     * where nobody spoke for [SILENCE_SPLIT_MS]. A tap while the last words are still being said
     * ends the conversation after them.
     */
    fun of(segments: List<Segment>, ends: List<Long>): List<Conversation> {
        val sorted = segments.sortedBy { it.startMs }
        val out = mutableListOf<MutableList<Segment>>()
        for (s in sorted) {
            val prev = out.lastOrNull()?.last()
            val split = prev == null ||
                s.startMs - prev.endMs >= SILENCE_SPLIT_MS ||
                ends.any { it >= prev.startMs && it < s.startMs }
            if (split) out += mutableListOf(s) else out.last() += s
        }
        return out.map { Conversation(it) }
    }

    /**
     * The audio of a day after its transcription [cursorMs], split where a [ends] double tap or
     * a [SILENCE_SPLIT_MS] hole between chunks falls. [chunks] are (start, duration) in epoch ms.
     */
    fun untranscribed(chunks: List<Pair<Long, Long>>, cursorMs: Long, ends: List<Long>): List<Untranscribed> {
        val out = mutableListOf<Untranscribed>()
        for ((start, length) in chunks.sortedBy { it.first }) {
            val end = start + length
            if (end <= cursorMs) continue
            val from = maxOf(start, cursorMs)
            val prev = out.lastOrNull()
            val split = prev == null || from - prev.endMs >= SILENCE_SPLIT_MS || ends.any { it >= prev.startMs && it < from }
            if (split) out += Untranscribed(from, end) else out[out.lastIndex] = prev.copy(endMs = maxOf(prev.endMs, end))
        }
        return out
    }

    /** Case- and accent-blind search («cancion» finds «canción»). */
    fun matches(text: String, query: String): Boolean {
        val q = fold(query.trim())
        return q.isNotEmpty() && fold(text).contains(q)
    }

    fun fold(s: String): String =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
}
