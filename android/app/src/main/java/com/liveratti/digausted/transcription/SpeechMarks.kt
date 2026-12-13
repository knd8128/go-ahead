package com.liveratti.digausted.transcription

import android.content.Context
import android.util.Log
import com.liveratti.digausted.pendant.PendantHost
import com.liveratti.digausted.recording.AudioStore
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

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
 * first one the day had heard. Only the newest day is heard. One fresh Silero per chunk: ≈ 2 MB loaded every 30 s, against a
 * gate whose state would otherwise leak across a hole in the audio.
 */
object SpeechMarker {
    private const val TAG = "digausted.speech"
    private val worker = Executors.newSingleThreadExecutor()

    fun onChunk(context: Context) {
        val app = context.applicationContext
        worker.execute { runCatching { catchUp(app) }.onFailure { Log.w(TAG, "speech marks failed", it) } }
    }

    private fun catchUp(app: Context) {
        val models = ModelFiles(app)
        if (!models.installGate()) return
        val store = PendantHost.of(app).store
        val day = synchronized(store) { store.days().firstOrNull() } ?: return
        val dir = File(store.root, day)
        val marks = SpeechMarks.read(dir)
        val chunks = synchronized(store) { store.chunks(day) }
        // A day first heard mid-way keeps its earlier audio whole (what was uploaded stays
        // named as it was); after the first heard chunk every chunk is heard.
        val first = if (marks.isEmpty) {
            chunks.lastOrNull()?.startedAtMs
        } else {
            chunks.firstOrNull { marks.knows(it.startedAtMs) }?.startedAtMs
        } ?: return
        val todo = chunks.filter { it.startedAtMs >= first && !marks.knows(it.startedAtMs) }
        if (todo.isEmpty()) return
        val pcm = OpusDecoder()
        for (chunk in todo) {
            val gate = SileroGate(models)
            val speech = try {
                SpeechMarks.hear(chunk, pcm, gate)
            } finally {
                gate.release()
            }
            SpeechMarks.append(dir, chunk.startedAtMs, chunk.startedAtMs + chunk.durationMs, speech)
        }
    }
}
