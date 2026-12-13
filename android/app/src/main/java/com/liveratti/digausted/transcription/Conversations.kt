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
    /**
     * This much silence between two segments ends a conversation, unless the user chose another
     * gap in Settings ([ConversationOptions.splitMs], 2026-12-06).
     */
    const val SILENCE_SPLIT_MS = 3 * 60_000L

    /** Kept around each stretch of speech found by the gate alone, so no word is clipped. */
    const val SPEECH_PAD_MS = 1_000L

    /** Silence inside a conversation shown as its own line, «[no speech · 1 min 20 s]». */
    const val SHOWN_GAP_MS = 30_000L

    /**
     * Splits a day's segments where the user double-tapped the pendant ([ends], epoch ms) or
     * where nobody spoke for [SILENCE_SPLIT_MS]. A tap while the last words are still being said
     * ends the conversation after them.
     */
    fun of(segments: List<Segment>, ends: List<Long>, splitMs: Long = SILENCE_SPLIT_MS): List<Conversation> {
        val sorted = segments.sortedBy { it.startMs }
        val out = mutableListOf<MutableList<Segment>>()
        for (s in sorted) {
            val prev = out.lastOrNull()?.last()
            val split = prev == null ||
                s.startMs - prev.endMs >= splitMs ||
                ends.any { it >= prev.startMs && it < s.startMs }
            if (split) out += mutableListOf(s) else out.last() += s
        }
        return out.map { Conversation(it) }
    }

    /**
     * The audio of a day after its transcription [cursorMs], split where a [ends] double tap or
     * a [splitMs] hole falls. [chunks] are (start, duration) in epoch ms.
     *
     * With [marks] (bridge mode, 2026-12-06) a hole is silence and not only missing audio: in a
     * chunk the speech gate has heard, only its stretches of speech count, padded by
     * [SPEECH_PAD_MS], and a chunk with no speech at all adds nothing. A chunk the gate has not
     * heard yet counts whole, as it always did, so nothing is dropped while the gate catches up.
     *
     * A chunk whose start is in [late] (ADR 0006: brought home by the offline sync) waits for the
     * transcriber wherever it falls, even behind the cursor.
     */
    fun untranscribed(
        chunks: List<Pair<Long, Long>>,
        cursorMs: Long,
        ends: List<Long>,
        splitMs: Long = SILENCE_SPLIT_MS,
        marks: SpeechMarks? = null,
        late: Set<Long> = emptySet(),
    ): List<Untranscribed> {
        val out = mutableListOf<Untranscribed>()
        for ((start, length) in chunks.sortedBy { it.first }) {
            val end = start + length
            val floor = if (start in late) 0L else cursorMs
            if (end <= floor) continue
            val heard = if (marks != null && marks.knows(start)) {
                marks.within(start, end).map { (a, b) -> maxOf(start, a - SPEECH_PAD_MS) to minOf(end, b + SPEECH_PAD_MS) }
            } else {
                listOf(start to end)
            }
            for ((a, b) in heard) {
                if (b <= floor) continue
                val from = maxOf(a, floor)
                val prev = out.lastOrNull()
                val split = prev == null || from - prev.endMs >= splitMs || ends.any { it >= prev.startMs && it < from }
                if (split) out += Untranscribed(from, b) else out[out.lastIndex] = prev.copy(endMs = maxOf(prev.endMs, b))
            }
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

/**
 * The two gaps the user sets in Settings (2026-12-06): how much silence ends a conversation, and
 * how long a finished conversation waits before it is copied to Drive.
 */
object ConversationOptions {
    private const val PREFS = "conversations"
    val SPLIT_MINUTES = listOf(1, 2, 3, 5, 10)
    const val DEFAULT_SPLIT_MINUTES = 3
    val UPLOAD_MINUTES = listOf(1, 3, 5, 15)
    const val DEFAULT_UPLOAD_MINUTES = 5

    private fun prefs(context: android.content.Context) =
        context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)

    fun splitMinutes(context: android.content.Context): Int =
        prefs(context).getInt("split", DEFAULT_SPLIT_MINUTES).takeIf { it in SPLIT_MINUTES } ?: DEFAULT_SPLIT_MINUTES

    fun setSplitMinutes(context: android.content.Context, minutes: Int) {
        if (minutes in SPLIT_MINUTES) prefs(context).edit().putInt("split", minutes).apply()
    }

    fun splitMs(context: android.content.Context): Long = splitMinutes(context) * 60_000L

    fun uploadMinutes(context: android.content.Context): Int =
        prefs(context).getInt("upload", DEFAULT_UPLOAD_MINUTES).takeIf { it in UPLOAD_MINUTES } ?: DEFAULT_UPLOAD_MINUTES

    fun setUploadMinutes(context: android.content.Context, minutes: Int) {
        if (minutes in UPLOAD_MINUTES) prefs(context).edit().putInt("upload", minutes).apply()
    }

    fun uploadWaitMs(context: android.content.Context): Long = uploadMinutes(context) * 60_000L
}
