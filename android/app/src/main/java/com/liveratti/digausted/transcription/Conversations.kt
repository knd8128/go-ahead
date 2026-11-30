package com.liveratti.digausted.transcription

/** A conversation is read from the segments, never stored (ADR 0004). */
data class Conversation(val segments: List<Segment>) {
    val startMs: Long get() = segments.first().startMs
    val endMs: Long get() = segments.last().endMs
    val durationMs: Long get() = endMs - startMs
    val text: String get() = segments.joinToString(" ") { it.text }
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

    /** Case- and accent-blind search («cancion» finds «canción»). */
    fun matches(text: String, query: String): Boolean {
        val q = fold(query.trim())
        return q.isNotEmpty() && fold(text).contains(q)
    }

    fun fold(s: String): String =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
}
