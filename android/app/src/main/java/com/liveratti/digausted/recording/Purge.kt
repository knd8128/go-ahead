package com.liveratti.digausted.recording

import com.liveratti.digausted.transcription.TranscriptStore
import java.time.LocalDate

/**
 * Deleting recordings the user no longer wants (asked for on 2026-12-01: see what is kept, and
 * let go of it by date). This is the only place that deletes a day, and it only ever runs
 * because the user asked for those dates — ADR 0003 still forbids the app evicting anything by
 * itself to make room.
 *
 * A day goes whole: its audio chunks and its transcript. The conversation ends the user marked
 * (`ends.log`) are left alone: they are a few bytes each and they are the only record of where
 * the user cut a conversation.
 */
object Purge {
    /** What is on the phone: the oldest and newest day with audio, how many days and bytes. */
    data class OnDisk(val oldest: String?, val newest: String?, val days: Int, val bytes: Long)

    /** What a purge would take, and what it took once it ran. */
    data class Taken(val days: List<String>, val bytes: Long)

    fun onDisk(audio: AudioStore): OnDisk {
        val days = audio.days().sorted()
        return OnDisk(days.firstOrNull(), days.lastOrNull(), days.size, audio.bytesOnDisk())
    }

    /** The stored days strictly before [cutoff] (`yyyy-MM-dd` sorts as its date). */
    fun before(days: List<String>, cutoff: LocalDate): List<String> =
        days.filter { it < cutoff.toString() }.sorted()

    /** The stored days from [from] to [to], both included. */
    fun between(days: List<String>, from: LocalDate, to: LocalDate): List<String> {
        val a = minOf(from, to).toString()
        val b = maxOf(from, to).toString()
        return days.filter { it in a..b }.sorted()
    }

    /** What [days] hold, without deleting anything. */
    fun weigh(days: List<String>, audio: AudioStore): Taken =
        Taken(days.sorted(), days.sumOf { audio.bytesOf(it) })

    /**
     * Deletes [days]. ⚠️ Stop transcription before calling: a run holding one of these days
     * would keep writing a transcript for audio that is gone.
     */
    fun delete(days: List<String>, audio: AudioStore, transcripts: TranscriptStore): Taken {
        var bytes = 0L
        val gone = mutableListOf<String>()
        for (day in days.sorted()) {
            bytes += audio.deleteDay(day)
            transcripts.deleteDay(day)
            gone += day
        }
        return Taken(gone, bytes)
    }

    /** «1.2 GB», «740 MB», «12 MB»: what the user is deciding about. */
    fun size(bytes: Long): String {
        val mb = bytes / (1L shl 20)
        return when {
            mb >= 1024 -> String.format(java.util.Locale.US, "%.1f GB", mb / 1024.0)
            mb >= 1 -> "$mb MB"
            // A first day of recording is a few hundred kilobytes: «0 MB» reads like nothing.
            else -> "${(bytes + (1L shl 10) - 1) / (1L shl 10)} KB"
        }
    }
}
