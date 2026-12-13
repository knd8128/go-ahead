package com.liveratti.digausted.transcription

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/** One stretch of speech, in the phone's wall clock (epoch ms), and what the recognizer heard. */
data class Segment(val startMs: Long, val endMs: Long, val text: String)

/**
 * The transcripts on this phone (ADR 0004), next to the audio and like it never backed up.
 *
 * Layout under [root], one pair per local day of audio:
 * - `<yyyy-MM-dd>.jsonl`: one segment per line, `{"s":startMs,"e":endMs,"t":"text"}`, appended
 *   and fsynced one by one, so a transcription stopped at any moment keeps everything it
 *   finished. A torn last line (power lost mid-write) is skipped on read.
 * - `<yyyy-MM-dd>.cursor`: epoch ms up to which that day's audio has been listened to, written
 *   when a stretch of audio held no speech. The day's real cursor is the later of this and the
 *   end of its last segment, so a segment and its cursor are never two writes that can disagree.
 * - `<yyyy-MM-dd>.late`: the start (epoch ms) of each chunk that arrived late — audio the
 *   pendant kept while no phone was near, brought home by the offline sync (ADR 0006) — one per
 *   line, until the transcriber has heard it. Such a chunk may land behind the cursor, which
 *   only moves forward, so it is heard on its own and never by the cursor's pass.
 *
 * Conversations are not stored: they are read from the segments ([Conversations]).
 */
class TranscriptStore(val root: File) {
    init {
        root.mkdirs()
    }

    /** Each day's cursor once read, so a long run does not re-read its own file per chunk. */
    private val cursors = HashMap<String, Long>()

    @Synchronized
    fun append(day: String, segment: Segment) {
        val line = JSONObject().put("s", segment.startMs).put("e", segment.endMs).put("t", segment.text).toString() + "\n"
        FileOutputStream(File(root, "$day.jsonl"), true).use { out ->
            out.write(line.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        cursors[day] = maxOf(cursors[day] ?: cursor(day), segment.endMs)
    }

    @Synchronized
    fun segments(day: String): List<Segment> {
        val file = File(root, "$day.jsonl")
        if (!file.exists()) return emptyList()
        return file.readLines(Charsets.UTF_8).mapNotNull { line ->
            try {
                val o = JSONObject(line)
                Segment(o.getLong("s"), o.getLong("e"), o.getString("t"))
            } catch (_: Exception) {
                null
            }
        }
    }

    /** Epoch ms up to which [day]'s audio has been transcribed; 0 if never. */
    @Synchronized
    fun cursor(day: String): Long = cursors.getOrPut(day) { readCursor(day) }

    private fun readCursor(day: String): Long {
        val written = try {
            File(root, "$day.cursor").readText().trim().toLong()
        } catch (_: Exception) {
            0L
        }
        return maxOf(written, segments(day).maxOfOrNull { it.endMs } ?: 0L)
    }

    /** Moves the cursor forward only: audio already listened to is never listened to twice. */
    @Synchronized
    fun advance(day: String, toMs: Long) {
        if (toMs <= cursor(day)) return
        val tmp = File(root, ".$day.cursor.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(toMs.toString().toByteArray())
            out.fd.sync()
        }
        tmp.renameTo(File(root, "$day.cursor"))
        cursors[day] = toMs
    }

    /** Each day's late chunks once read. */
    private val lates = HashMap<String, MutableSet<Long>>()

    /**
     * The chunks of [day] that arrived late and still wait for the transcriber, by start. Written
     * BEFORE the chunk itself is filed, so no pass of the cursor can hear it first.
     */
    @Synchronized
    fun late(day: String): Set<Long> = lates.getOrPut(day) { readLate(day) }.toSet()

    @Synchronized
    fun addLate(day: String, startMs: Long) {
        val set = lates.getOrPut(day) { readLate(day) }
        if (!set.add(startMs)) return
        FileOutputStream(File(root, "$day.late"), true).use { out ->
            out.write("$startMs\n".toByteArray())
            out.fd.sync()
        }
    }

    /** The transcriber has heard these late chunks (or they are gone): they stop being late. */
    @Synchronized
    fun doneLate(day: String, starts: Collection<Long>) {
        val set = lates.getOrPut(day) { readLate(day) }
        if (!set.removeAll(starts.toSet())) return
        val file = File(root, "$day.late")
        if (set.isEmpty()) {
            file.delete()
            return
        }
        val tmp = File(root, ".$day.late.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(set.sorted().joinToString("") { "$it\n" }.toByteArray())
            out.fd.sync()
        }
        tmp.renameTo(file)
    }

    private fun readLate(day: String): MutableSet<Long> = try {
        File(root, "$day.late").readLines().mapNotNull { it.trim().toLongOrNull() }.toMutableSet()
    } catch (_: Exception) {
        mutableSetOf()
    }

    /** Deletes one day's transcript, only because the user asked for that day to go. */
    @Synchronized
    fun deleteDay(day: String) {
        File(root, "$day.jsonl").delete()
        File(root, "$day.cursor").delete()
        File(root, "$day.late").delete()
        cursors.remove(day)
        lates.remove(day)
    }

    /** Days that have any transcript at all, newest first. */
    @Synchronized
    fun days(): List<String> =
        (root.listFiles { f -> f.name.endsWith(".jsonl") } ?: emptyArray()).map { it.name.removeSuffix(".jsonl") }.sortedDescending()
}
