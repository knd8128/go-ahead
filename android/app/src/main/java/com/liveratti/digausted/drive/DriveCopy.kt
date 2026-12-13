package com.liveratti.digausted.drive

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import com.liveratti.digausted.pendant.PendantHost
import com.liveratti.digausted.recording.Places
import com.liveratti.digausted.transcription.ChargingJob
import com.liveratti.digausted.transcription.Conversations
import com.liveratti.digausted.transcription.TranscriptionHost
import java.io.File
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The optional copy to the user's own Google Drive (ADR 0001 follow-up): off by default, Wi-Fi
 * only by default, straight from the phone to the user's Drive with the `drive.file` scope.
 * The user authorizes once from Settings; after that [DriveJob] copies in the background.
 */
object DriveCopy {
    private const val TAG = "digausted.drive"
    const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    private const val PREFS = "drive"

    fun request(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    /** What Settings shows. */
    data class State(
        val on: Boolean = false,
        val wifiOnly: Boolean = true,
        val account: String? = null,
        val lastCopyMs: Long = 0,
        val copied: Int = 0,
        /** Google asks the user again (access removed, password changed): only the screen can do it. */
        val needsSignIn: Boolean = false,
        val failed: Boolean = false,
        val running: Boolean = false,
        /** The top folder in the user's Drive, «Go Ahead» unless the user renamed it. */
        val folder: String = DriveSync.ROOT_NAME,
    )

    private val listeners = mutableSetOf<(State) -> Unit>()
    @Volatile private var running = false

    fun listen(l: (State) -> Unit) = synchronized(listeners) { listeners += l }
    fun unlisten(l: (State) -> Unit) = synchronized(listeners) { listeners -= l }

    fun state(context: Context): State {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return State(
            on = p.getBoolean("on", false),
            wifiOnly = p.getBoolean("wifi_only", true),
            account = p.getString("account", null),
            lastCopyMs = p.getLong("last_copy", 0),
            copied = p.getInt("copied", 0),
            needsSignIn = p.getBoolean("needs_sign_in", false),
            failed = p.getBoolean("failed", false),
            running = running,
            folder = folderName(p.getString("folder", null)),
        )
    }

    private fun edit(context: Context, block: android.content.SharedPreferences.Editor.() -> Unit) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply(block).apply()
        val s = state(context)
        synchronized(listeners) { listeners.toList() }.forEach { it(s) }
    }

    /** The user authorized Drive from Settings: turn the copy on and start it. */
    fun turnOn(context: Context) {
        edit(context) {
            putBoolean("on", true)
            putBoolean("needs_sign_in", false)
            putBoolean("failed", false)
        }
        DriveJob.schedule(context)
        DriveJob.soon(context)
    }

    /** Stops copying. What is already in Drive stays there; the ledger is kept, so turning it on again does not upload twice. */
    fun turnOff(context: Context) {
        edit(context) { putBoolean("on", false) }
        DriveJob.schedule(context)
    }

    /**
     * The name of the top folder. Anything a folder name cannot hold is dropped and an empty
     * name is the default, so the copy always has somewhere to go. What is already in Drive
     * stays where it is; what comes next goes to the new folder.
     */
    fun setFolder(context: Context, name: String) {
        edit(context) { putString("folder", folderName(name)) }
        DriveJob.soon(context)
    }

    fun folderName(name: String?): String =
        (name ?: "").replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().take(60)
            .ifEmpty { DriveSync.ROOT_NAME }

    fun setWifiOnly(context: Context, on: Boolean) {
        edit(context) { putBoolean("wifi_only", on) }
        DriveJob.schedule(context, reset = true)
    }

    private fun ledger(context: Context) = DriveLedger(File(context.noBackupFilesDir, "drive/ledger.json"))

    /**
     * One copy run, on the caller's thread. Gets a token without any screen (the grant made in
     * Settings), plans every day and uploads what changed. Returns false to retry later.
     */
    fun run(context: Context, stop: () -> Boolean): Boolean {
        val app = context.applicationContext
        if (!state(app).on || running) return true
        running = true
        edit(app) {}
        try {
            val client = Identity.getAuthorizationClient(app)
            var auth = Tasks.await(client.authorize(request()), 30, TimeUnit.SECONDS)
            if (auth.hasResolution()) {
                Log.w(TAG, "Drive needs the user to authorize again")
                edit(app) { putBoolean("needs_sign_in", true) }
                return true
            }
            var token = auth.accessToken ?: return false
            val ledger = ledger(app)
            val scratch = File(app.cacheDir, "drive")
            val root = state(app).folder
            val byDay = plan(app, ledger, root)
            val planned = byDay.values.flatten()
            var uploaded = 0
            for (attempt in 0..1) {
                try {
                    val drive = HttpDrive(token, stop = stop)
                    val sync = DriveSync(drive, ledger, scratch, rootName = root, stop = stop)
                    uploaded += sync.run(planned)
                    // A day before yesterday that is all in Drive and has nothing left to
                    // transcribe will not change again: the next runs skip it.
                    if (!stop()) {
                        val before = java.time.LocalDate.now().minusDays(1).toString()
                        val transcriber = TranscriptionHost.of(app)
                        for ((day, files) in byDay) {
                            if (day >= before || !files.all { sync.inDrive(it) }) continue
                            if (ChargingJob.transcribeHere(app) && transcriber.pendingMs(day) > 0) continue
                            ledger.setDone(day, root)
                        }
                    }
                    if (state(app).account == null) drive.account()?.let { a -> edit(app) { putString("account", a) } }
                    break
                } catch (e: DriveError) {
                    if (e.code != 401 || attempt == 1) throw e
                    // The token expired between grant and use: drop it from the cache and ask again.
                    Tasks.await(client.clearToken(ClearTokenRequest.builder().setToken(token).build()), 30, TimeUnit.SECONDS)
                    auth = Tasks.await(client.authorize(request()), 30, TimeUnit.SECONDS)
                    token = auth.accessToken ?: return false
                }
            }
            Log.i(TAG, "copy run: $uploaded uploaded, ${ledger.copied} in Drive")
            edit(app) {
                putBoolean("failed", false)
                putInt("copied", ledger.copied)
                if (uploaded > 0 || state(app).lastCopyMs == 0L) putLong("last_copy", System.currentTimeMillis())
            }
            return !stop()
        } catch (e: Exception) {
            Log.w(TAG, "copy run failed", e)
            edit(app) { putBoolean("failed", true) }
            return false
        } finally {
            running = false
            edit(app) {}
        }
    }

    /** True when the newest audio on the phone ended less than the split plus the upload wait ago. */
    fun audioSettling(context: Context): Boolean {
        val store = PendantHost.of(context.applicationContext).store
        val newest = synchronized(store) {
            store.days().firstOrNull()?.let { day -> store.chunks(day).maxOfOrNull { it.startedAtMs + it.durationMs } }
        } ?: return false
        return System.currentTimeMillis() - newest < DriveJob.settleDelayMs(context)
    }

    /**
     * Every day's settled conversations, as files, plus the day's place file. With transcription
     * off the audio does not wait for text, so the days come from the recording itself and not
     * from the transcripts. A past day already all in Drive is skipped ([DriveLedger.isDone]).
     */
    private fun plan(app: Context, ledger: DriveLedger, root: String): Map<String, List<Planned>> {
        val store = PendantHost.of(app).store
        val transcripts = TranscriptionHost.of(app).transcripts
        val places = Places.of(app).log
        val transcribe = ChargingJob.transcribeHere(app)
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val placesName = app.getString(com.liveratti.digausted.R.string.places_csv_name)
        val split = com.liveratti.digausted.transcription.ConversationOptions.splitMs(app)
        val wait = com.liveratti.digausted.transcription.ConversationOptions.uploadWaitMs(app)
        val days = (transcripts.days() + synchronized(store) { store.days() } + places.days()).distinct().sorted()
        return days.filterNot { ledger.isDone(it, root) }.associateWith { day ->
            val record = com.liveratti.digausted.transcription.Days.read(app, day)
            DrivePlan.day(
                day, record.conversations, record.waiting, record.chunks, zone, now,
                places = if (Places.enabled(app)) places.csv(day) else null,
                placesName = placesName,
                transcribe = transcribe,
                splitMs = split,
                waitMs = wait,
                early = ledger.pieces(day),
            )
        }
    }

    /**
     * Which of a day's files are in Drive and which failed, for the coloured mark in the day's
     * list (2026-12-06). Read from the ledger the copy writes after every file.
     */
    class Marks(private val ledger: DriveLedger?) {
        private val pieces = mutableMapOf<String, List<Piece>>()

        /**
         * The name the copy gives the stretch `[startMs, endMs)`: the name its audio already has
         * in Drive when it went up before its text (0.9.0), otherwise [fallback].
         */
        fun base(day: String, startMs: Long, endMs: Long, fallback: String): String {
            val l = ledger ?: return fallback
            val known = synchronized(pieces) { pieces.getOrPut(day) { l.pieces(day) } }
            return known.firstOrNull { it.startMs < endMs && it.endMs > startMs }?.base ?: fallback
        }

        fun uploaded(day: String, name: String): Boolean = ledger?.fileId("$day/$name") != null
        fun failed(day: String, name: String): Boolean = ledger?.hasFailed("$day/$name") == true
        /** Drive's HTTP code for the last failed upload, 0 when no answer came (0.9.0). */
        fun failureCode(day: String, name: String): Int = ledger?.failureCode("$day/$name") ?: 0
        /** When the file last reached Drive (0 if not, or not known), for Today's place line (0.8.0). */
        fun uploadedAt(day: String, name: String): Long = ledger?.uploadedAt("$day/$name") ?: 0L
    }

    fun marks(context: Context): Marks =
        Marks(if (state(context).on) ledger(context.applicationContext) else null)

    /**
     * The user asked, on a conversation's status map, to try its upload again (0.9.0): its red
     * mark goes and a run starts as soon as the network the user allows is there.
     */
    fun retry(context: Context, day: String, names: List<String>) {
        val app = context.applicationContext
        if (!state(app).on) return
        val ledger = ledger(app)
        names.forEach { ledger.clearFailure("$day/$it") }
        edit(app) { putBoolean("failed", false) }
        DriveJob.soon(app)
    }
}

/**
 * Copies to Drive in the background: every [PERIOD_MS] with the network the user allows
 * (unmetered by default), and once soon after the user turns it on or a transcription run ends.
 */
class DriveJob : JobService() {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        worker.execute {
            val ok = DriveCopy.run(this) { stopped }
            jobFinished(params, !ok && !stopped)
            // The last piece of a recording that ended minutes ago was left to settle, and with
            // transcription off no chunk will come to ask again: look once more after it settles.
            // A job cannot reschedule its own id while it runs (that stops it), so the follow-up
            // takes the other one.
            if (ok && DriveCopy.audioSettling(this)) {
                afterAudio(this, if (params.jobId == LATER_ID) SOON_ID else LATER_ID)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        return true
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val PERIODIC_ID = 4
        private const val SOON_ID = 5
        private const val LATER_ID = 6
        private const val PERIOD_MS = 60 * 60_000L

        private fun network(context: Context) =
            if (DriveCopy.state(context).wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY

        /** Idempotent, like the transcription job's: an existing schedule keeps its period. */
        fun schedule(context: Context, reset: Boolean = false) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!DriveCopy.state(context).on) {
                scheduler.cancel(PERIODIC_ID)
                scheduler.cancel(SOON_ID)
                scheduler.cancel(LATER_ID)
                return
            }
            if (reset) scheduler.cancel(PERIODIC_ID)
            if (scheduler.getPendingJob(PERIODIC_ID) == null) {
                scheduler.schedule(
                    JobInfo.Builder(PERIODIC_ID, ComponentName(context, DriveJob::class.java))
                        .setRequiredNetworkType(network(context))
                        .setRequiresBatteryNotLow(true)
                        .setPersisted(true)
                        .setPeriodic(PERIOD_MS)
                        .build(),
                )
            }
        }

        /**
         * A chunk reached the disk: it asks for one run once its conversation can have settled.
         * Since 0.9.0 the audio goes up without waiting for its text, so this holds with
         * transcription on too (before, only a finished transcription run woke the copy, and a
         * long queue held the audio back). A pending run is never replaced: under continuous
         * recording a run still happens every [settleDelayMs] instead of being pushed back by
         * every chunk.
         */
        fun afterAudio(context: Context, id: Int = LATER_ID) {
            if (!DriveCopy.state(context).on) return
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(id) != null) return
            scheduler.schedule(
                JobInfo.Builder(id, ComponentName(context, DriveJob::class.java))
                    .setRequiredNetworkType(network(context))
                    .setMinimumLatency(settleDelayMs(context))
                    .build(),
            )
        }

        /**
         * The silence that ends a conversation plus the user's upload wait (2026-12-06), and
         * half a minute, so the run finds the conversation already settled.
         */
        fun settleDelayMs(context: Context): Long =
            com.liveratti.digausted.transcription.ConversationOptions.splitMs(context) +
                com.liveratti.digausted.transcription.ConversationOptions.uploadWaitMs(context) + 30_000L

        /** A one-off run as soon as the allowed network is there. */
        fun soon(context: Context) {
            if (!DriveCopy.state(context).on) return
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(SOON_ID, ComponentName(context, DriveJob::class.java))
                    .setRequiredNetworkType(network(context))
                    .build(),
            )
        }
    }
}
