package com.liveratti.digausted.recording

import com.liveratti.digausted.pendant.ChunkCutter
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The pendant's audio on this phone, and nowhere else (ADR 0001).
 *
 * Layout under [root]:
 * - `<yyyy-MM-dd>/<startMs>-<durationMs>.ogg`: one ~30 s chunk each, Ogg Opus with the
 *   pendant's own packets ([OggOpus]). The day is the phone's local date when the chunk
 *   started; the name alone gives start and length, so a day is summed without opening a
 *   file, and a sort of the folder is the order of the day.
 * - `ends.log`: one epoch-millisecond per line, each a conversation end the user marked with a
 *   double tap. Phase 2 transcribes per conversation (whole conversations beat VAD cuts),
 *   and these are the boundaries the user gave by hand.
 * - `dropped.count`: packets the store refused (empty or oversized), counted, never silent.
 *
 * ⚠️⚠️ **Durable before it returns.** Every chunk is written to a dot-file, fsynced, then
 * renamed into place, so a reader only ever sees whole files and a crash loses at most the
 * ≤ 30 s still in RAM. Nothing is ever evicted to make room: this is their day, and a full
 * disk is said on screen ([lowOnSpace]), not solved by deleting the oldest morning.
 *
 * Not thread-safe by itself; callers share it through `synchronized` on the instance.
 */
class AudioStore(
    val root: File,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) {
    init {
        root.mkdirs()
    }

    class Stored(val file: File, val startedAtMs: Long, val durationMs: Long)

    @get:Synchronized
    var dropped: Int = readInt(DROPPED_FILE)
        private set

    /**
     * Writes the chunk as one Ogg Opus file. True iff it landed whole. Never touches the
     * network. [encoder] says which microphone made it — the pendant or this phone — and is
     * written into the file's own tags, so a chunk on disk still says where it came from.
     */
    @Synchronized
    fun file(chunk: ChunkCutter.Chunk, encoder: String = PENDANT): Boolean {
        val packets = chunk.packets.filter { p ->
            val ok = p.isNotEmpty() && p.size <= MAX_PACKET_BYTES
            if (!ok) bumpDropped()
            ok
        }
        if (packets.isEmpty()) return true
        val startMs = Math.round(chunk.startedAt * 1000)
        val durationMs = packets.sumOf { OggOpus.samples48k(it).toLong() } / 48
        val bytes = OggOpus.write(
            packets,
            serial = (startMs xor (startMs ushr 32)).toInt(),
            comments = listOf("DIGA_USTED_STARTED_AT_MS=$startMs", "ENCODER=$encoder"),
        )
        val day = File(root, dayOf(startMs)).apply { mkdirs() }
        return durable(day, String.format("%013d-%d.ogg", startMs, durationMs), bytes)
    }

    /** The user's double tap: the conversation before [atMs] is over. */
    @Synchronized
    fun endConversation(atMs: Long) {
        try {
            FileOutputStream(File(root, ENDS_FILE), true).use { out ->
                out.write("$atMs\n".toByteArray())
                out.fd.sync()
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun conversationEnds(): List<Long> = try {
        File(root, ENDS_FILE).readLines().mapNotNull { it.trim().toLongOrNull() }.sorted()
    } catch (_: Exception) {
        emptyList()
    }

    /** Days with audio, newest first. */
    @Synchronized
    fun days(): List<String> =
        (root.listFiles { f -> f.isDirectory && DAY.matches(f.name) } ?: emptyArray()).map { it.name }.sortedDescending()

    /** One day's chunks, oldest first. */
    @Synchronized
    fun chunks(day: String): List<Stored> {
        // Names only, no stat per file: the name already says start and length, and the
        // durable write only ever renames whole files into place.
        val dir = File(root, day)
        return (dir.list() ?: emptyArray())
            .mapNotNull { name -> parse(name)?.let { (start, length) -> Stored(File(dir, name), start, length) } }
            .sortedBy { it.startedAtMs }
    }

    @Synchronized
    fun recordedMs(day: String): Long = chunks(day).sumOf { it.durationMs }

    @Synchronized
    fun bytesOnDisk(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    @Synchronized
    fun bytesOf(day: String): Long =
        File(root, day).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /**
     * Deletes one day's audio and says how many bytes went. ⚠️ Called only because the user
     * asked for that day to go (ADR 0003 follow-up, 2026-12-02): nothing here ever deletes to
     * make room.
     */
    @Synchronized
    fun deleteDay(day: String): Long {
        if (!DAY.matches(day)) return 0
        val directory = File(root, day)
        if (!directory.isDirectory) return 0
        val bytes = directory.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return if (directory.deleteRecursively()) bytes else 0
    }

    /** Less than a day and a half of audio left on the phone's disk. */
    fun lowOnSpace(): Boolean = root.usableSpace < LOW_SPACE_BYTES

    fun dayOf(epochMs: Long): String = LocalDate.ofInstant(Instant.ofEpochMilli(epochMs), zone()).toString()

    private fun durable(directory: File, name: String, bytes: ByteArray): Boolean {
        val tmp = File(directory, ".$name.tmp")
        return try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            if (!tmp.renameTo(File(directory, name))) {
                tmp.delete()
                return false
            }
            // The rename itself, best effort: not every filesystem lets a directory be forced.
            try {
                FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
            } catch (_: Exception) {
            }
            true
        } catch (_: Exception) {
            tmp.delete()
            false
        }
    }

    private fun readInt(name: String): Int = try {
        File(root, name).readText().trim().toInt()
    } catch (_: Exception) {
        0
    }

    private fun bumpDropped() {
        dropped += 1
        try {
            File(root, DROPPED_FILE).writeText(dropped.toString())
        } catch (_: Exception) {
        }
    }

    companion object {
        const val MAX_PACKET_BYTES = 0xFFFF
        const val PENDANT = "Omi pendant"
        const val PHONE = "phone microphone"
        /** ~1.5 days of pendant Opus (≈ 70 MB a day) plus room for the transcriber's work. */
        const val LOW_SPACE_BYTES = 500L shl 20
        private const val DROPPED_FILE = "dropped.count"
        private const val ENDS_FILE = "ends.log"
        private val DAY = Regex("""\d{4}-\d{2}-\d{2}""")
        private val CHUNK = Regex("""^(\d+)-(\d+)\.ogg$""")

        /** (startMs, durationMs) from a name this store wrote, or null. */
        fun parse(name: String): Pair<Long, Long>? {
            // Compiled once: a day holds ~2 900 chunks and every list of the day parses each name.
            val m = CHUNK.find(name) ?: return null
            return m.groupValues[1].toLong() to m.groupValues[2].toLong()
        }
    }
}
