package com.liveratti.digausted.transcription

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.liveratti.digausted.pendant.PendantHost
import java.io.File
import java.util.concurrent.Executors

/**
 * Owns transcription, one per process (ADR 0004). Two callers start it: the user's «Transcribe
 * now» ([TranscribeService], no time limit) and the charging job ([ChargingJob], a slice of a few
 * minutes at a time). Only one run happens at a time; a second request while one runs joins it,
 * and the user's request lifts the job's time limit.
 */
class TranscriptionHost private constructor(context: Context) {
    private val app = context.applicationContext
    val audio = PendantHost.of(app).store
    val transcripts = TranscriptStore(File(app.noBackupFilesDir, "transcripts"))
    val models = ModelFiles(app)

    enum class Phase { IDLE, PREPARING_MODEL, TRANSCRIBING }

    data class Status(
        val phase: Phase = Phase.IDLE,
        val doneMs: Long = 0,
        val totalMs: Long = 0,
        /** The last run stopped on an error (not a cancel). */
        val failed: Boolean = false,
    )

    @Volatile var status = Status()
        private set

    private val listeners = mutableSetOf<(Status) -> Unit>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "transcription").apply { priority = Thread.MIN_PRIORITY } }
    private var running = false
    @Volatile private var stopRequested = false
    @Volatile private var deadline = Long.MAX_VALUE
    private val onDone = mutableListOf<(Boolean) -> Unit>()

    fun listen(l: (Status) -> Unit) = synchronized(listeners) { listeners += l }
    fun unlisten(l: (Status) -> Unit) = synchronized(listeners) { listeners -= l }

    /** Audio not yet transcribed, per day, newest first. Reads files; call off the main thread when it can be long. */
    fun pending(): List<Pair<String, Long>> = transcriber(null).pending()

    /** One day's audio not transcribed yet, without reading the other days. */
    fun pendingMs(day: String): Long = transcriber(null).pendingMs(day)

    /**
     * Starts a run, or joins the one running. [sliceMs] limits it (the charging job); null means
     * until done (the user asked). [done] gets true when nothing is left to transcribe.
     */
    @Synchronized
    fun start(sliceMs: Long?, done: (Boolean) -> Unit) {
        val until = sliceMs?.let { SystemClock.elapsedRealtime() + it } ?: Long.MAX_VALUE
        onDone += done
        if (running) {
            if (until > deadline) deadline = until
            return
        }
        running = true
        stopRequested = false
        deadline = until
        worker.execute { runOnce() }
    }

    /** Stops the run between two steps; everything finished so far is kept. */
    fun cancel() {
        stopRequested = true
    }

    private fun runOnce() {
        var finished = false
        var failed = false
        var engine: Parakeet? = null
        try {
            if (!models.ready()) {
                publish(Status(Phase.PREPARING_MODEL))
                if (!models.install { f -> publish(Status(Phase.PREPARING_MODEL, (f * 1000).toLong(), 1000)) }) {
                    Log.w(TAG, "no speech model on this phone")
                    failed = true
                    return
                }
            }
            publish(Status(Phase.TRANSCRIBING))
            val t0 = SystemClock.elapsedRealtime()
            engine = Parakeet(models)
            Log.i(TAG, "model loaded in ${SystemClock.elapsedRealtime() - t0} ms")
            finished = transcriber(engine).run(
                stop = { stopRequested || SystemClock.elapsedRealtime() > deadline },
            ) { done, total -> publish(Status(Phase.TRANSCRIBING, done, total)) }
            Log.i(TAG, "run ended, finished=$finished, ${SystemClock.elapsedRealtime() - t0} ms")
        } catch (e: Throwable) {
            Log.e(TAG, "transcription failed", e)
            failed = true
        } finally {
            engine?.release()
            val callbacks = synchronized(this) {
                running = false
                onDone.toList().also { onDone.clear() }
            }
            publish(Status(failed = failed))
            callbacks.forEach { it(finished) }
            // New text may have settled a conversation: let the Drive copy look (no-op when it is off).
            com.liveratti.digausted.drive.DriveJob.afterText(app)
        }
    }

    private fun transcriber(engine: Parakeet?): Transcriber = Transcriber(
        audio, transcripts, OpusDecoder(),
        newGate = { engine?.newGate() ?: error("no engine") },
        engine = engine ?: object : SpeechEngine {
            override fun text(samples: FloatArray) = error("no engine")
        },
    )

    private fun publish(s: Status) {
        status = s
        synchronized(listeners) { listeners.toList() }.forEach { it(s) }
    }

    companion object {
        private const val TAG = "digausted.transcription"

        @Volatile private var instance: TranscriptionHost? = null

        fun of(context: Context): TranscriptionHost = instance ?: synchronized(this) {
            instance ?: TranscriptionHost(context).also { instance = it }
        }
    }
}
