package com.liveratti.digausted.transcription

import com.liveratti.digausted.recording.AudioStore
import java.io.File

/** Pendant audio as 16 kHz mono floats, the rate the speech gate and the recognizer take. */
fun interface PcmSource {
    fun pcm16k(file: File): FloatArray
}

/** The speech gate (Silero VAD in the app): cuts a continuous stream into stretches of speech. */
interface SpeechGate {
    class Cut(val startSample: Long, val samples: FloatArray)

    fun accept(samples: FloatArray)
    fun inSpeech(): Boolean
    /** The stream ended: whatever speech is open becomes a cut. */
    fun flush()
    fun poll(): Cut?
    /** Forgets everything heard, so one gate can hear chunks that do not follow one another. */
    fun reset() {}
    fun release()
}

/** The recognizer (Parakeet in the app): one stretch of speech in, its text out. */
interface SpeechEngine {
    fun text(samples: FloatArray): String
}

/**
 * The pipeline of ADR 0004: a day's stored chunks → 16 kHz PCM → speech gate → recognizer →
 * [TranscriptStore]. It is resumable at any moment: everything before the day's cursor was
 * already listened to, every finished segment is on disk before the next one starts, and a
 * cancelled run simply stops between two steps.
 *
 * Chunks are grouped into **runs** of audio with no hole between them; a run is fed to one
 * speech gate as one continuous stream, so a sentence that crosses a 30 s chunk boundary is one
 * segment. A hole (the link dropped, the pendant was muted) closes the run.
 *
 * The open tail (today's last run, still being recorded) is not flushed: its unfinished speech
 * stays before the cursor's position and is heard again, whole, on the next run.
 */
class Transcriber(
    private val audio: AudioStore,
    private val transcripts: TranscriptStore,
    private val pcm: PcmSource,
    private val newGate: () -> SpeechGate,
    private val engine: SpeechEngine,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Progress, in milliseconds of audio. */
    fun interface Progress {
        fun at(doneMs: Long, totalMs: Long)
    }

    /** Audio not yet transcribed, per day, newest day first. */
    fun pending(): List<Pair<String, Long>> = synchronized(audio) { audio.days() }.mapNotNull { day ->
        val ms = pendingMs(day)
        if (ms > 0) day to ms else null
    }

    fun pendingMs(day: String): Long {
        val cursor = transcripts.cursor(day)
        val late = transcripts.late(day)
        return synchronized(audio) { audio.chunks(day) }.sumOf { c ->
            val end = c.startedAtMs + c.durationMs
            when {
                c.startedAtMs in late -> c.durationMs
                end <= cursor -> 0L
                else -> end - maxOf(cursor, c.startedAtMs)
            }
        }
    }

    /**
     * Transcribes every day with pending audio, newest first (the user most likely wants today),
     * until done or [stop] says so. Returns true when nothing is left.
     */
    fun run(stop: () -> Boolean, progress: Progress): Boolean {
        val work = pending()
        val total = work.sumOf { it.second }
        var done = 0L
        for ((day, _) in work) {
            if (stop()) return false
            val before = pendingMs(day)
            val finished = day(day, stop) { dayDone -> progress.at(done + dayDone, total) }
            done += before - pendingMs(day)
            progress.at(done, total)
            if (!finished) return false
        }
        return pending().isEmpty()
    }

    /** One day, oldest audio first. False if stopped. */
    fun day(day: String, stop: () -> Boolean, progress: (Long) -> Unit = {}): Boolean {
        val startCursor = transcripts.cursor(day)
        val all = synchronized(audio) { audio.chunks(day) }
        // A late chunk (ADR 0006) at or after the cursor is not behind anything: the cursor's own
        // pass hears it in order, so it stops being late. One still behind the cursor is heard
        // on its own, after the cursor's pass, so it never moves the cursor over audio not heard.
        val late = transcripts.late(day)
        val listed = all.mapTo(HashSet()) { it.startedAtMs }
        val ahead = late.filter { it >= startCursor && it in listed }
        if (ahead.isNotEmpty()) transcripts.doneLate(day, ahead)
        val behind = late - ahead.toSet()
        val chunks = all.filter { it.startedAtMs !in behind && it.startedAtMs + it.durationMs > startCursor }
        if (!cursorPass(day, runs(chunks), stop, progress)) return false
        return latePass(day, all.filter { it.startedAtMs in behind }, stop)
    }

    /**
     * The late chunks behind the cursor, run by run, each heard whole from its own start. The
     * cursor already passed them, so [TranscriptStore.advance] is a no-op here and a segment
     * only lands in the log.
     */
    private fun latePass(day: String, late: List<AudioStore.Stored>, stop: () -> Boolean): Boolean {
        for (run in runs(late)) {
            val gate = newGate()
            try {
                val base = run.first().startedAtMs
                for (chunk in run) {
                    if (stop()) return false
                    gate.accept(pcm.pcm16k(chunk.file))
                    drain(day, gate, base, stop) ?: return false
                }
                gate.flush()
                drain(day, gate, base, stop) ?: return false
            } finally {
                gate.release()
            }
            transcripts.doneLate(day, run.map { it.startedAtMs })
        }
        return true
    }

    private fun cursorPass(
        day: String,
        runs: List<List<AudioStore.Stored>>,
        stop: () -> Boolean,
        progress: (Long) -> Unit,
    ): Boolean {
        var listened = 0L
        for ((i, run) in runs.withIndex()) {
            val last = i == runs.lastIndex
            val open = last && run.last().let { it.startedAtMs + it.durationMs } > now() - OPEN_TAIL_MS
            val gate = newGate()
            try {
                var base = -1L
                var fed = 0L
                for (chunk in run) {
                    if (stop()) return false
                    val cursor = transcripts.cursor(day)
                    var samples = pcm.pcm16k(chunk.file)
                    if (base < 0) {
                        // The run starts at the cursor when the cursor falls inside its first chunk.
                        val skip = ((cursor - chunk.startedAtMs).coerceAtLeast(0) * SAMPLES_PER_MS).toInt()
                        if (skip > 0) samples = if (skip >= samples.size) FloatArray(0) else samples.copyOfRange(skip, samples.size)
                        base = maxOf(chunk.startedAtMs, cursor)
                    }
                    gate.accept(samples)
                    fed += samples.size
                    drain(day, gate, base, stop) ?: return false
                    if (!gate.inSpeech()) transcripts.advance(day, base + fed / SAMPLES_PER_MS)
                    listened += chunk.durationMs
                    progress(listened)
                }
                if (!open) {
                    gate.flush()
                    drain(day, gate, base, stop) ?: return false
                    val end = run.last().let { it.startedAtMs + it.durationMs }
                    transcripts.advance(day, end)
                }
            } finally {
                gate.release()
            }
        }
        return true
    }

    /** Recognizes every finished cut and files it. Null if stopped. */
    private fun drain(day: String, gate: SpeechGate, base: Long, stop: () -> Boolean): Unit? {
        while (true) {
            if (stop()) return null
            val cut = gate.poll() ?: return Unit
            val start = base + cut.startSample / SAMPLES_PER_MS
            val end = start + cut.samples.size / SAMPLES_PER_MS
            val text = engine.text(cut.samples).trim()
            if (text.isNotEmpty()) {
                transcripts.append(day, Segment(start, end, text))
            } else {
                transcripts.advance(day, end)
            }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val SAMPLES_PER_MS = SAMPLE_RATE / 1000

        /** Chunks closer than this are one continuous run (the cutter's own rounding is a few ms). */
        const val RUN_GAP_MS = 1_500L

        /** A run that ended less than this ago may still be growing: its open speech waits. */
        const val OPEN_TAIL_MS = 2 * 60_000L

        fun runs(chunks: List<AudioStore.Stored>): List<List<AudioStore.Stored>> {
            val out = mutableListOf<MutableList<AudioStore.Stored>>()
            for (c in chunks.sortedBy { it.startedAtMs }) {
                val prev = out.lastOrNull()?.last()
                if (prev != null && c.startedAtMs - (prev.startedAtMs + prev.durationMs) <= RUN_GAP_MS) {
                    out.last() += c
                } else {
                    out += mutableListOf(c)
                }
            }
            return out
        }
    }
}
