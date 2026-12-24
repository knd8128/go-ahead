package com.liveratti.digausted.transcription

import android.content.Context
import android.os.Debug
import android.util.Log
import com.liveratti.digausted.pendant.PendantHost
import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.recording.Places
import com.liveratti.digausted.recording.Usage
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Where the speech gate heard speech in each chunk of a day, written beside the audio as
 * `<day>/speech.log` (2026-12-06). It is what lets a phone that does not transcribe still end a
 * conversation on silence: the pendant streams without a pause, so missing audio never shows a
 * gap, and only the gate can tell silence from speech.
 *
 * Two kinds of line, epoch ms: `c <start> <end>` says the chunk starting at `start` was heard,
 * `s <start> <end>` is one stretch of speech in it. A chunk heard with no `s` line is silence.
 * The file can always be rebuilt from the audio, so it is appended without fsync; deleting a
 * day's folder deletes it with the audio.
 */
class SpeechMarks(private val heard: Set<Long>, private val speech: List<Pair<Long, Long>>) {
    fun knows(chunkStartMs: Long): Boolean = chunkStartMs in heard

    /** The stretches of speech that overlap `[startMs, endMs)`, oldest first. */
    fun within(startMs: Long, endMs: Long): List<Pair<Long, Long>> =
        speech.filter { (a, b) -> a < endMs && b > startMs }

    val isEmpty: Boolean get() = heard.isEmpty()

    companion object {
        const val FILE = "speech.log"
        val NONE = SpeechMarks(emptySet(), emptyList())

        fun read(dayDir: File): SpeechMarks {
            val f = File(dayDir, FILE)
            if (!f.isFile) return NONE
            val heard = HashSet<Long>()
            val speech = ArrayList<Pair<Long, Long>>()
            try {
                f.forEachLine { line ->
                    val p = line.trim().split(' ')
                    if (p.size != 3) return@forEachLine
                    val a = p[1].toLongOrNull() ?: return@forEachLine
                    val b = p[2].toLongOrNull() ?: return@forEachLine
                    when (p[0]) {
                        "c" -> heard += a
                        "s" -> if (b > a) speech += a to b
                    }
                }
            } catch (_: Exception) {
                return NONE
            }
            return SpeechMarks(heard, speech.sortedBy { it.first })
        }

        /** One heard chunk and its speech, as one append. */
        fun append(dayDir: File, chunkStartMs: Long, chunkEndMs: Long, speech: List<Pair<Long, Long>>) {
            val text = buildString {
                for ((a, b) in speech) append("s $a $b\n")
                append("c $chunkStartMs $chunkEndMs\n")
            }
            try {
                FileOutputStream(File(dayDir, FILE), true).use { it.write(text.toByteArray()) }
            } catch (_: Exception) {
            }
        }

        /**
         * The speech of one chunk through a fresh gate: every cut it gives, as epoch ms. A
         * pure function of the gate, so it is tested without the model.
         */
        fun hear(chunk: AudioStore.Stored, pcm: PcmSource, gate: SpeechGate): List<Pair<Long, Long>> {
            val samples = pcm.pcm16k(chunk.file)
            val out = mutableListOf<Pair<Long, Long>>()
            gate.accept(samples)
            gate.flush()
            while (true) {
                val cut = gate.poll() ?: break
                val start = chunk.startedAtMs + cut.startSample / SAMPLES_PER_MS
                out += start to start + cut.samples.size / SAMPLES_PER_MS
            }
            return out
        }

        private const val SAMPLES_PER_MS = Transcriber.SAMPLE_RATE / 1000
    }
}

/**
 * Hears each chunk as it is filed, on one background thread. Until 0.9.0 only while the phone
 * did not transcribe; now always, because the audio still waiting for the transcriber needs its
 * silences too, to end and go to Drive before its text. A
 * restart leaves a few chunks unheard; the next chunk of that day hears them too, from the
 * first one the day had heard. Only the newest day is heard, and the end of the one before.
 *
 * Since 0.12.0 (ADR 0007) it hears in batches of [BATCH] chunks instead of waking for each one,
 * decodes with [NativeOpus], and one Silero hears the whole batch, reset between chunks so no
 * state leaks across a hole. Whoever needs the marks up to date asks: the Drive copy before it
 * plans ([now]), the screen while it is open ([soon]).
 */
object SpeechMarker {
    private const val TAG = "digausted.speech"
    private val worker = Executors.newSingleThreadExecutor()

    /** Five minutes of audio: far below what any split or upload wait could notice. */
    private const val BATCH = 10
    /** Up to this many chunks (30 min) a day with nothing heard yet has just begun. */
    private const val BEGUN = 60
    private val unheard = AtomicInteger(0)

    /** A chunk reached the disk; every [BATCH] of them are heard together. */
    fun onChunk(context: Context) {
        // «Only when it starts» needs to know of a start while the phone is still there.
        val batch = if (Places.startOnly(context)) 2 else BATCH
        if (unheard.incrementAndGet() >= batch) soon(context)
    }

    /** Hears what is waiting, in the background. */
    fun soon(context: Context) {
        val app = context.applicationContext
        worker.execute { now(app) }
    }

    /** Hears what is waiting, on the caller's thread. */
    @Synchronized
    fun now(context: Context) {
        val app = context.applicationContext
        unheard.set(0)
        runCatching {
            val store = PendantHost.of(app).store
            val days = synchronized(store) { store.days().take(2) }
            days.forEachIndexed { i, day -> catchUp(app, day, newest = i == 0) }
        }.onFailure { Log.w(TAG, "speech marks failed", it) }
    }

    private fun catchUp(app: Context, day: String, newest: Boolean) {
        val models = ModelFiles(app)
        if (!models.installGate()) return
        val store = PendantHost.of(app).store
        val dir = File(store.root, day)
        val marks = SpeechMarks.read(dir)
        if (marks.isEmpty && !newest) return
        val chunks = synchronized(store) { store.chunks(day) }
        // A day first heard mid-way keeps its earlier audio whole (what was uploaded stays
        // named as it was); after the first heard chunk every chunk is heard. A day that has
        // just begun is heard from its first chunk: its first batch is not «mid-way».
        val first = if (marks.isEmpty) {
            chunks.getOrNull(if (chunks.size <= BEGUN) 0 else chunks.size - BATCH)?.startedAtMs
        } else {
            chunks.firstOrNull { marks.knows(it.startedAtMs) }?.startedAtMs
        } ?: return
        val todo = chunks.filter { it.startedAtMs >= first && !marks.knows(it.startedAtMs) }
        if (todo.isEmpty()) return
        val fresh = mutableListOf<Pair<Long, Long>>()
        val cpu = Debug.threadCpuTimeNanos()
        val gate = SileroGate(models)
        try {
            for (chunk in todo) {
                val speech = SpeechMarks.hear(chunk, NativeOpus, gate)
                gate.reset()
                SpeechMarks.append(dir, chunk.startedAtMs, chunk.startedAtMs + chunk.durationMs, speech)
                fresh += speech
            }
        } finally {
            gate.release()
            Usage.add(app, Usage.GATE_CHUNKS, todo.size.toLong())
            Usage.add(app, Usage.GATE_MS, (Debug.threadCpuTimeNanos() - cpu) / 1_000_000)
        }
        if (newest) Places.of(app).onSpeech(fresh, synchronized(store) { store.conversationEnds() })
    }
}
