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
import com.liveratti.digausted.recording.Usage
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
        val rhythm: Rhythm = Rhythm.EACH,
        /** Audio leaves the phone this many days after it was recorded, once in Drive; 0 never (ADR 0008). */
        val keepDays: Int = 0,
        /** What the last automatic deletion freed, and when; 0 when none has run. */
        val freedBytes: Long = 0,
        val freedAtMs: Long = 0,
    )

    /** How often the copy goes out (0.12.0). */
    enum class Rhythm(val minutes: Int) { EACH(0), HALF_HOUR(30), HOUR(60), CHARGING(0) }

    /** The choices for [State.keepDays]. */
    val KEEP_DAYS = listOf(0, 7, 14, 30)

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
            rhythm = Rhythm.entries.firstOrNull { it.name == p.getString("rhythm", null) } ?: Rhythm.EACH,
            keepDays = p.getInt("keep_days", 0).takeIf { it in KEEP_DAYS } ?: 0,
            freedBytes = p.getLong("freed_bytes", 0),
            freedAtMs = p.getLong("freed_at", 0),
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

    fun setRhythm(context: Context, rhythm: Rhythm) {
        edit(context) { putString("rhythm", rhythm.name) }
        DriveJob.schedule(context, reset = true)
    }

    fun setKeepDays(context: Context, days: Int) {
        if (days !in KEEP_DAYS) return
        edit(context) {
            putInt("keep_days", days)
            putString("freed_day", null)
        }
        if (days > 0) DriveJob.soon(context)
    }

    @Volatile private var shared: DriveLedger? = null

    private fun ledger(context: Context): DriveLedger = shared ?: synchronized(this) {
        shared ?: DriveLedger(File(context.applicationContext.noBackupFilesDir, "drive/ledger.json")).also { shared = it }
    }

    /** Late audio landed on a past [day] (the offline sync): the copy has to look at it again. */
    fun reopen(context: Context, day: String) {
        changes.merge(day, 1, Int::plus)
        ledger(context).undone(day)
    }

    /** How many times each day was reopened: a run in progress must not close one it planned before. */
    private val changes = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** «Upload now» was tapped while a run was going: it goes again, with those rules, when it ends. */
    @Volatile private var forceNext = false

    /** Whether the network in use now is one the user allows for the copy. */
    private fun allowedNow(app: Context): Boolean =
        !state(app).wifiOnly || app.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered == false

    /**
     * One copy run, on the caller's thread. Plans every day first and asks Google for a token
     * only when something is left to upload or to free, so a run with nothing to do costs no
     * network at all (0.12.0). The token comes without any screen (the grant made in Settings).
     * [force] is the user's «Upload now»: any network, and no waiting after a conversation ends.
     * Returns false to retry later.
     */
    fun run(context: Context, force: Boolean = false, stop: () -> Boolean): Boolean {
        val app = context.applicationContext
        if (!state(app).on) return true
        synchronized(this) {
            if (running) {
                if (force) forceNext = true
                return true
            }
            running = true
        }
        edit(app) {}
        try {
            Usage.add(app, Usage.DRIVE_RUNS)
            // The network can change between Android starting the job and now.
            if (!force && !allowedNow(app)) return false
            // The plan ends each conversation on its silence, which the gate hears in batches.
            com.liveratti.digausted.transcription.SpeechMarker.now(app)
            val ledger = ledger(app)
            val root = state(app).folder
            val seen = changes.toMap()
            val byDay = plan(app, ledger, root, force)
            val planned = byDay.values.flatten()
            // Never on «Upload now»: it can send audio first, and the user asked for one upload.
            val freeing = if (force) emptyList() else daysToFree(app)
            if (planned.all { ledger.holds(it) } && freeing.isEmpty()) {
                markDone(app, ledger, root, byDay, seen)
                edit(app) { putBoolean("failed", false) }
                return true
            }
            Usage.add(app, Usage.DRIVE_ONLINE)
            val client = Identity.getAuthorizationClient(app)
            var auth = Tasks.await(client.authorize(request()), 30, TimeUnit.SECONDS)
            if (auth.hasResolution()) {
                Log.w(TAG, "Drive needs the user to authorize again")
                edit(app) { putBoolean("needs_sign_in", true) }
                return true
            }
            var token = auth.accessToken ?: return false
            val scratch = File(app.cacheDir, "drive")
            var uploaded = 0
            for (attempt in 0..1) {
                try {
                    val drive = HttpDrive(token, stop = stop)
                    val sync = DriveSync(
                        drive, ledger, scratch, rootName = root, stop = stop,
                        onUploaded = { bytes ->
                            Usage.add(app, Usage.UPLOADS)
                            Usage.add(app, Usage.UPLOAD_KB, bytes / 1024)
                        },
                    )
                    uploaded += sync.run(planned)
                    if (!stop()) markDone(app, ledger, root, byDay, seen)
                    if (!stop()) free(app, sync, freeing, stop)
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
            if (forceNext) {
                forceNext = false
                DriveJob.force(app)
            }
        }
    }

    /**
     * A day before yesterday that is all in Drive and has nothing left to transcribe will not
     * change again: the next runs skip it.
     */
    private fun markDone(app: Context, ledger: DriveLedger, root: String, byDay: Map<String, List<Planned>>, seen: Map<String, Int>) {
        val before = java.time.LocalDate.now().minusDays(1).toString()
        for ((day, files) in byDay) {
            if (day < before && changes[day] == seen[day] && files.all { ledger.holds(it) } && !awaitsText(app, day)) ledger.setDone(day, root)
        }
    }

    private fun awaitsText(app: Context, day: String): Boolean =
        ChargingJob.transcribeHere(app) && TranscriptionHost.of(app).pendingMs(day) > 0

    // -- letting go of what is already in Drive (ADR 0008) ----------------------------------

    /** The days old enough to leave the phone, looked at once a day; empty while the user has it off. */
    private fun daysToFree(app: Context): List<String> {
        val keep = state(app).keepDays
        val today = java.time.LocalDate.now()
        if (keep == 0 || prefs(app).getString("freed_day", null) == today.toString()) return emptyList()
        val store = PendantHost.of(app).store
        return FreeRules.old(synchronized(store) { store.days() }, today, keep)
    }

    /**
     * Deletes the audio of each of [days] that Drive itself says it still holds, file by file.
     * Only the audio: the text and the places stay. A day with anything missing in Drive, or
     * with audio still waiting for its text, stays whole on the phone.
     */
    private fun free(app: Context, sync: DriveSync, days: List<String>, stop: () -> Boolean) {
        if (days.isEmpty()) return
        val store = PendantHost.of(app).store
        var bytes = 0L
        for (day in days) {
            if (stop()) return
            // The user can turn it off while this runs.
            if (state(app).keepDays == 0) return
            if (awaitsText(app, day)) continue
            try {
                bytes += freeDay(app, sync, store, day)
            } catch (e: DriveError) {
                if (e.code == 401) throw e
                // One day Drive will not answer for does not hold back the others.
                Log.w(TAG, "could not check $day in Drive", e)
            }
        }
        Log.i(TAG, "freed $bytes bytes already in Drive")
        edit(app) {
            putString("freed_day", java.time.LocalDate.now().toString())
            if (bytes > 0) {
                putLong("freed_bytes", bytes)
                putLong("freed_at", System.currentTimeMillis())
            }
        }
    }

    /** Deletes the audio of [day] if Drive holds it all; how many bytes went, 0 when it stays. */
    private fun freeDay(app: Context, sync: DriveSync, store: com.liveratti.digausted.recording.AudioStore, day: String): Long {
        val ledger = ledger(app)
        val record = com.liveratti.digausted.transcription.Days.read(app, day)
        val heard = Heard(app, record)
        val held = ledger.audio(day).values.flatten().toSet()
        val wordless = record.chunks.filter { it.startedAtMs !in held && heard.wordless(it) }
        val rest = record.chunks - wordless.toSet()
        // A day with nothing but such speech has no file in Drive yet, and nothing to confirm.
        val nothingElse = wordless.isNotEmpty() && rest.all(heard::silent)
        if (!nothingElse && !sync.confirmed(day, rest, heard::silent)) return 0
        if (wordless.isNotEmpty()) {
            // Somebody spoke and no text came of it, so no conversation took it to Drive.
            val stretches = com.liveratti.digausted.transcription.Conversations.untranscribed(
                wordless.map { it.startedAtMs to it.durationMs }, 0L, emptyList(),
                com.liveratti.digausted.transcription.ConversationOptions.splitMs(app), heard.marks,
            )
            sync.run(DrivePlan.audioOnly(day, stretches, wordless, ledger.bases(day), ZoneId.systemDefault()))
            if (!sync.confirmed(day, record.chunks, heard::silent)) return 0
        }
        return synchronized(store) {
            // Late audio may have landed while Drive was answering: then the day waits.
            if (store.chunks(day).map { it.startedAtMs } != record.chunks.map { it.startedAtMs }) return 0
            // Marked first: a crash in between leaves names nobody writes to, never a file lost.
            ledger.setFreed(day, System.currentTimeMillis())
            store.deleteDay(day)
        }
    }

    /**
     * Which of [days] are not all in Drive, as far as the phone knows, for the dialog that
     * deletes by hand (0.12.0). Null when the copy is off: there is nothing to compare with.
     */
    fun missing(context: Context, days: List<String>): List<String>? {
        val app = context.applicationContext
        if (!state(app).on) return null
        val ledger = ledger(app)
        return days.filter { day ->
            val record = com.liveratti.digausted.transcription.Days.read(app, day)
            // A day whose audio already left has nothing more to lose than its text.
            if (record.chunks.isEmpty()) return@filter false
            val held = ledger.audio(day).values.flatten().toSet()
            held.isEmpty() || !FreeRules.covered(record.chunks, held, Heard(app, record)::silent)
        }
    }

    /**
     * The user is deleting [days] by hand: what Drive holds of them is never written over. Called
     * before the audio goes, and again after it for what a copy in progress read in between.
     */
    fun freed(context: Context, days: List<String>) {
        if (!state(context).on && ledger(context).copied == 0) return
        val now = System.currentTimeMillis()
        days.forEach { ledger(context).setFreed(it, now) }
    }

    /** What the phone knows about who talks in each chunk of [record]. */
    private class Heard(app: Context, record: com.liveratti.digausted.transcription.DayRecord) {
        val marks = com.liveratti.digausted.transcription.SpeechMarks.read(File(PendantHost.of(app).store.root, record.day))
        private val transcripts = TranscriptionHost.of(app).transcripts
        private val cursor = transcripts.cursor(record.day)
        private val late = transcripts.late(record.day)
        private val segments = transcripts.segments(record.day)

        /** Nobody talks in it, so it was never meant for Drive. Only the speech gate can say so. */
        fun silent(c: com.liveratti.digausted.recording.AudioStore.Stored): Boolean =
            marks.knows(c.startedAtMs) && marks.within(c.startedAtMs, c.startedAtMs + c.durationMs).isEmpty()

        /** The transcriber went over it and wrote nothing, although somebody may be talking. */
        fun wordless(c: com.liveratti.digausted.recording.AudioStore.Stored): Boolean {
            val end = c.startedAtMs + c.durationMs
            return !silent(c) && end <= cursor && c.startedAtMs !in late && segments.none { it.startMs < end && it.endMs > c.startedAtMs }
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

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
    private fun plan(app: Context, ledger: DriveLedger, root: String, force: Boolean): Map<String, List<Planned>> {
        val store = PendantHost.of(app).store
        val transcripts = TranscriptionHost.of(app).transcripts
        val places = Places.of(app).log
        val wait = if (force) 0L else com.liveratti.digausted.transcription.ConversationOptions.uploadWaitMs(app)
        val days = (transcripts.days() + synchronized(store) { store.days() } + places.days()).distinct().sorted()
        return days.filterNot { ledger.isDone(it, root) }.associateWith { day ->
            val record = com.liveratti.digausted.transcription.Days.read(app, day)
            val files = planDay(app, ledger, record, if (Places.enabled(app)) places.csv(day) else null, wait)
            // A new point changes today's place file every few minutes: on its own it goes up
            // once an hour, and with any audio that goes (0.12.0).
            val late = files.filterNot { ledger.holds(it) }
            val alone = late.singleOrNull()?.takeIf { it.mime == "text/csv" }
            val fresh = alone != null && System.currentTimeMillis() - ledger.uploadedAt(alone.key) < PLACES_ALONE_MS
            if (fresh && !force && day == java.time.LocalDate.now().toString()) files - alone!! else files
        }
    }

    private const val PLACES_ALONE_MS = 60 * 60_000L

    private fun planDay(
        app: Context,
        ledger: DriveLedger,
        record: com.liveratti.digausted.transcription.DayRecord,
        places: String?,
        waitMs: Long,
    ): List<Planned> = DrivePlan.day(
        record.day, record.conversations, record.waiting, record.chunks, ZoneId.systemDefault(), System.currentTimeMillis(),
        places = places,
        placesName = app.getString(com.liveratti.digausted.R.string.places_csv_name),
        transcribe = ChargingJob.transcribeHere(app),
        splitMs = com.liveratti.digausted.transcription.ConversationOptions.splitMs(app),
        waitMs = waitMs,
        early = ledger.reserved(record.day).let { gone -> ledger.pieces(record.day).filter { it.base !in gone } },
        reserved = ledger.reserved(record.day),
    )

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
            return known.firstOrNull { it.startMs < endMs && it.endMs > startMs }?.base
                ?: DrivePlan.free(fallback, emptySet(), known)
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
    /** Ids of the jobs Android asked to stop; two of them can be here at once. */
    private val stopped = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.jobId
        stopped.remove(id)
        worker.execute {
            // With a rhythm of its own the hourly run would only add to it.
            val rhythm = DriveCopy.state(this).rhythm.minutes * 60_000L
            if (id == PERIODIC_ID && System.currentTimeMillis() - lastRun < rhythm) {
                jobFinished(params, false)
                return@execute
            }
            lastRun = System.currentTimeMillis()
            val ok = DriveCopy.run(this, force = id == FORCE_ID) { id in stopped }
            // «Upload now» is one try on any network. What it could not send goes with the user's
            // own rules: retried here, it would go on sending over mobile data for hours.
            if (id == FORCE_ID && !ok) soon(this)
            jobFinished(params, !ok && id != FORCE_ID && id !in stopped)
            // The last piece of a recording that ended minutes ago was left to settle, and with
            // transcription off no chunk will come to ask again: look once more after it settles.
            // A job cannot reschedule its own id while it runs (that stops it), so the follow-up
            // takes the other one.
            if (ok && DriveCopy.audioSettling(this)) {
                afterAudio(this, ending = id)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped += params.jobId
        return params.jobId != FORCE_ID
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val PERIODIC_ID = 4
        private const val SOON_ID = 5
        private const val LATER_ID = 6
        private const val FORCE_ID = 7
        private const val PERIOD_MS = 60 * 60_000L
        @Volatile private var lastRun = 0L

        private fun network(context: Context) =
            if (DriveCopy.state(context).wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY

        /** Idempotent, like the transcription job's: an existing schedule keeps its period. */
        fun schedule(context: Context, reset: Boolean = false) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!DriveCopy.state(context).on) {
                scheduler.cancel(PERIODIC_ID)
                scheduler.cancel(SOON_ID)
                scheduler.cancel(LATER_ID)
                scheduler.cancel(FORCE_ID)
                return
            }
            if (reset) {
                // The ones already waiting were built with the rules the user has just changed:
                // «Wi-Fi only» used to miss a run that was already on its way (0.12.0).
                val waiting = listOf(SOON_ID, LATER_ID).any { scheduler.getPendingJob(it) != null }
                listOf(PERIODIC_ID, SOON_ID, LATER_ID).forEach { scheduler.cancel(it) }
                if (waiting) afterAudio(context)
            }
            if (scheduler.getPendingJob(PERIODIC_ID) == null) {
                scheduler.schedule(
                    JobInfo.Builder(PERIODIC_ID, ComponentName(context, DriveJob::class.java))
                        .setRequiredNetworkType(network(context))
                        .setRequiresBatteryNotLow(true)
                        .setRequiresCharging(charging(context))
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
         * every chunk. [ending] is the run that asks from its last line, which does not count.
         */
        fun afterAudio(context: Context, ending: Int? = null) {
            if (!DriveCopy.state(context).on) return
            val scheduler = context.getSystemService(JobScheduler::class.java)
            // Either one waiting is enough: two of them would halve the user's rhythm.
            if (listOf(SOON_ID, LATER_ID).any { it != ending && scheduler.getPendingJob(it) != null }) return
            val id = if (ending == LATER_ID) SOON_ID else LATER_ID
            scheduler.schedule(
                JobInfo.Builder(id, ComponentName(context, DriveJob::class.java))
                    .setRequiredNetworkType(network(context))
                    .setMinimumLatency(maxOf(settleDelayMs(context), DriveCopy.state(context).rhythm.minutes * 60_000L))
                    .setRequiresCharging(charging(context))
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

        private fun charging(context: Context) = DriveCopy.state(context).rhythm == DriveCopy.Rhythm.CHARGING

        /** A transcription run ended: its text goes up now, or with the next run of the user's rhythm. */
        fun afterText(context: Context) {
            if (DriveCopy.state(context).rhythm == DriveCopy.Rhythm.EACH) soon(context) else afterAudio(context)
        }

        /** «Upload now»: on any network, whatever «Wi-Fi only» and the rhythm say (0.12.0). */
        fun force(context: Context) {
            if (!DriveCopy.state(context).on) return
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(FORCE_ID, ComponentName(context, DriveJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .build(),
            )
        }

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
