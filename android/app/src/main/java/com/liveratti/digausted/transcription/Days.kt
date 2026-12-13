package com.liveratti.digausted.transcription

import android.content.Context
import com.liveratti.digausted.pendant.PendantHost
import com.liveratti.digausted.recording.AudioStore
import java.io.File

/**
 * One day as every screen and the Drive copy read it: its chunks, its transcribed
 * conversations and the audio still without text, split by the same gap. Read one day at a
 * time (2026-12-06): reading every day at once is what made the app slow to open.
 */
class DayRecord(
    val day: String,
    val chunks: List<AudioStore.Stored>,
    val conversations: List<Conversation>,
    val waiting: List<Untranscribed>,
) {
    val recordedMs: Long get() = chunks.sumOf { it.durationMs }
}

object Days {
    fun read(context: Context, day: String): DayRecord {
        val app = context.applicationContext
        val store = PendantHost.of(app).store
        val transcripts = TranscriptionHost.of(app).transcripts
        val split = ConversationOptions.splitMs(app)
        val ends = synchronized(store) { store.conversationEnds() }
        val chunks = synchronized(store) { store.chunks(day) }
        // The transcriber's segments split what has text; the speech gate's marks split the audio
        // still waiting for it, in either mode (0.9.0: with transcription on too, so the audio
        // ends on silence and goes to Drive without waiting for the queue).
        val marks = SpeechMarks.read(File(store.root, day))
        return DayRecord(
            day,
            chunks,
            Conversations.of(transcripts.segments(day), ends, split),
            Conversations.untranscribed(chunks.map { it.startedAtMs to it.durationMs }, transcripts.cursor(day), ends, split, marks, transcripts.late(day)),
        )
    }
}
