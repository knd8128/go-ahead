package com.liveratti.digausted

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.liveratti.digausted.drive.DriveCopy
import com.liveratti.digausted.drive.DriveJob
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.liveratti.digausted.transcription.ConversationOptions
import com.liveratti.digausted.transcription.DayRecord
import com.liveratti.digausted.transcription.Days
import com.liveratti.digausted.transcription.PauseWindows
import com.liveratti.digausted.transcription.SpeechMarker
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.FileProvider
import androidx.compose.ui.unit.dp
import com.liveratti.digausted.pendant.ButtonPolicy.SingleTap
import com.liveratti.digausted.pendant.LinkLedger
import com.liveratti.digausted.pendant.LinkReport
import com.liveratti.digausted.pendant.Mute
import com.liveratti.digausted.pendant.Omi
import com.liveratti.digausted.pendant.OfflineView
import com.liveratti.digausted.pendant.PendantBridge
import com.liveratti.digausted.pendant.PendantHost
import com.liveratti.digausted.pendant.PendantService
import com.liveratti.digausted.pendant.PendantSwitch
import com.liveratti.digausted.transcription.ChargingJob
import com.liveratti.digausted.transcription.Conversation
import com.liveratti.digausted.transcription.Conversations
import com.liveratti.digausted.transcription.Export
import com.liveratti.digausted.ui.ConversationPlayer
import com.liveratti.digausted.ui.PlayerBar
import com.liveratti.digausted.transcription.TranscribeService
import com.liveratti.digausted.transcription.TranscriptionHost
import com.liveratti.digausted.transcription.Untranscribed
import com.liveratti.digausted.recording.Mic
import com.liveratti.digausted.recording.MicRecorder
import com.liveratti.digausted.recording.MicService
import com.liveratti.digausted.recording.PlaceRules
import com.liveratti.digausted.recording.Places
import com.liveratti.digausted.recording.Purge
import com.liveratti.digausted.recording.Usage
import com.liveratti.digausted.transcription.TimeWindow
import com.liveratti.digausted.transcription.TimeWindows
import com.liveratti.digausted.ui.Appearance
import com.liveratti.digausted.ui.CalendarScreen
import com.liveratti.digausted.ui.Card
import com.liveratti.digausted.ui.Chip
import com.liveratti.digausted.ui.CustomWindowDialog
import com.liveratti.digausted.ui.GoAheadTheme
import com.liveratti.digausted.ui.Palette
import com.liveratti.digausted.ui.PurgeDialog
import com.liveratti.digausted.ui.SectionLabel
import com.liveratti.digausted.ui.StorageCard
import com.liveratti.digausted.ui.SwitchRow
import com.liveratti.digausted.ui.ThemeChoice
import com.liveratti.digausted.ui.WindowsCard
import com.liveratti.digausted.ui.isDark
import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The app's three tabs, in the look of design proposal A: Today (the pendant's state and what
 * is recorded and transcribed on the phone), Search (over the transcripts), and Settings (the
 * pendant's and transcription's); a conversation opens over the tabs with its text and its two exports (ADR 0004).
 * Audio not transcribed yet is listed too, so it can be exported without waiting; several
 * conversations, or whole days, can be selected and exported as one audio file and one text.
 *
 * ⚠️ Bluetooth is asked for HERE, when the pendant is turned on, and nowhere else. The screen
 * can END a mute but never start one: only the hold on the pendant starts it. «Pause» turns the
 * pendant off (the ledger records it as stopped on the phone), which is not a mute.
 */
class MainActivity : ComponentActivity() {
    private lateinit var host: PendantHost
    private val main = Handler(Looper.getMainLooper())

    private val enabled = mutableStateOf(false)
    private val holdMutes = mutableStateOf(true)
    private val cap = mutableStateOf(Mute.DEFAULT_CAP)
    private val status = mutableStateOf(PendantBridge.Status())
    private val days = mutableStateOf(listOf<Pair<String, Long>>())
    private val dropped = mutableStateOf(0)
    private val lowSpace = mutableStateOf(false)
    private val message = mutableStateOf<String?>(null)
    private val pinned = mutableStateOf<String?>(null)
    private val pendantName = mutableStateOf(DEFAULT_PENDANT_NAME)
    private val confirmingForget = mutableStateOf(false)

    private lateinit var transcription: TranscriptionHost
    private val io = Executors.newSingleThreadExecutor()
    private val tStatus = mutableStateOf(TranscriptionHost.Status())
    private val pending = mutableStateOf(mapOf<String, Long>())
    private val modelAvailable = mutableStateOf(true)
    /**
     * The days read so far, one at a time (2026-12-06): today and the day on screen, and any
     * day a search or the calendar opened. Never every day at once.
     */
    private val loaded = mutableStateOf(mapOf<String, DayRecord>())
    /** The day the Transcripts tab shows. */
    private val shownDay = mutableStateOf(today())
    /** Every day's transcripts, read only when the user searches. */
    private val searchIndex = mutableStateOf<Map<String, List<Conversation>>?>(null)
    private val uploads = mutableStateOf(DriveCopy.Marks(null))
    private val tab = mutableStateOf(Tab.TODAY)
    private val editingFilters = mutableStateOf(false)
    private val showingInfo = mutableStateOf(false)
    /** Past days' recorded time, read once: a finished day does not grow. */
    private val pastRecorded = HashMap<String, Long>()
    private val opened = mutableStateOf<Pair<String, Long>?>(null)
    /** The row whose upload the user asked to try again, to say so on its status map. */
    private val retried = mutableStateOf<Pair<String, Long>?>(null)
    /** The pendant's link records, read when the user opens the connection screen (0.9.0). */
    private val linkRecords = mutableStateOf<List<LinkLedger.Record>?>(null)
    private val selecting = mutableStateOf(false)
    private val anyTime = mutableStateOf(true)
    /**
     * Selected time ranges (epoch ms), not row keys: audio that gets transcribed while selected
     * becomes a conversation with a slightly different start, and must stay selected.
     */
    private val selected = mutableStateOf(setOf<LongRange>())
    private var lastAudioRead = 0L
    private val pauseWindows = mutableStateOf(listOf<TimeWindow>())
    private val ledLevel = mutableIntStateOf(-1)
    private val vibratePendant = mutableStateOf(false)
    private val bluetoothSaver = mutableStateOf(false)
    /** «Upload now» was tapped with no connection at all: said until a copy runs. */
    private val uploadOffline = mutableStateOf(false)
    private val offlineSync = mutableStateOf(false)
    private val vibratePhone = mutableStateOf(false)
    private val singleTap = mutableStateOf(SingleTap.NOTHING)
    private val canOverlay = mutableStateOf(true)
    private val tapAppLabel = mutableStateOf<String?>(null)
    private val pickingApp = mutableStateOf(false)
    private val placeNow = mutableStateOf<PlaceNow?>(null)
    private val splitMinutes = mutableIntStateOf(ConversationOptions.DEFAULT_SPLIT_MINUTES)
    private val uploadMinutes = mutableIntStateOf(ConversationOptions.DEFAULT_UPLOAD_MINUTES)
    private var lastPhase = TranscriptionHost.Phase.IDLE
    private var lastRead = 0L
    private val onTranscription: (TranscriptionHost.Status) -> Unit = { s ->
        main.post {
            tStatus.value = s
            val now = System.currentTimeMillis()
            if (s.phase != lastPhase || now - lastRead > 15_000) {
                val changed = s.phase != lastPhase
                lastPhase = s.phase
                lastRead = now
                readTranscripts(full = changed)
            }
        }
    }

    /** Which hours of the day the lists show, and the one the user set from the list itself. */
    private val windows = mutableStateOf(listOf<TimeWindow>())
    private val hoursFilter = mutableStateOf<TimeWindow?>(null)
    private val askingWindow = mutableStateOf(false)
    private val calendar = mutableStateOf(false)
    private val theme = mutableStateOf(ThemeChoice.SYSTEM)

    private val mic = mutableStateOf(Mic.State())
    private val micMessage = mutableStateOf<String?>(null)
    private val onMic: (Mic.State) -> Unit = { s ->
        main.post {
            mic.value = s
            // What the phone just recorded is a day, a pending amount and weight on disk: the
            // screen it was started from shows all three, so all three are read again.
            if (!s.recording) {
                readTranscripts()
                readDisk()
            }
        }
    }

    private val savePlaces = mutableStateOf(false)
    private val placesMessage = mutableStateOf<String?>(null)
    private val placesStatus = mutableStateOf<Places.Status?>(null)
    private val placesEvery = mutableIntStateOf(Places.DEFAULT_EVERY_MINUTES)
    private val placesMode = mutableStateOf(Places.DEFAULT_MODE)

    /** Whether this phone transcribes at all, or only keeps and copies the audio (2026-12-02). */
    private val transcribeHere = mutableStateOf(true)

    /** Whether Android lets the recording run without putting the app to sleep. */
    private val keepAwake = mutableStateOf(true)

    private val onDisk = mutableStateOf(Purge.OnDisk(null, null, 0, 0))
    private val confirmingPurge = mutableStateOf<Purge.Taken?>(null)
    /** Of the days about to go, those not all in Drive; null when the copy is off. */
    private val purgeMissing = mutableStateOf<List<String>?>(null)
    /** The days the user picked for the automatic deletion, until the dialog answers (ADR 0008). */
    private val confirmingKeep = mutableStateOf<Int?>(null)
    private val purgeMessage = mutableStateOf<String?>(null)

    private val drive = mutableStateOf(DriveCopy.State())
    private val driveMessage = mutableStateOf<String?>(null)
    private val onDrive: (DriveCopy.State) -> Unit = { s ->
        main.post {
            val ended = drive.value.running && !s.running
            drive.value = s
            if (s.running) uploadOffline.value = false
            // What went up shows now, and not with the next chunk.
            if (ended) {
                readTranscripts()
                readDisk()
            }
        }
    }

    /** Google's own consent screen for the Drive copy; it comes back here with the grant. */
    private val authorizeDrive = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        try {
            driveAuthorized(Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(r.data))
        } catch (e: Exception) {
            driveMessage.value = getString(R.string.drive_not_connected)
        }
    }

    private val permissions: List<String> =
        PendantSwitch.PERMISSIONS + if (Build.VERSION.SDK_INT >= 33) listOf("android.permission.POST_NOTIFICATIONS") else emptyList()

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        if (PendantSwitch.PERMISSIONS.all { answers[it] == true }) {
            setEnabled(true)
        } else {
            message.value = getString(R.string.bluetooth_denied)
        }
    }

    /** The microphone, asked for the first time «Record with this phone» is tapped. */
    private val askMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startMic() else micMessage.value = getString(R.string.mic_denied)
    }

    /** Where it was recorded, asked only when that switch goes on. */
    private val askPlaces = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        if (answers.values.any { it }) {
            Places.setEnabled(this, true)
            savePlaces.value = true
            placesMessage.value = null
            PendantService.sync(this)
        } else {
            placesMessage.value = getString(R.string.places_denied)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        title = getString(R.string.main_title)
        host = PendantHost.of(this)
        transcription = TranscriptionHost.of(this)
        ChargingJob.schedule(this)
        anyTime.value = ChargingJob.anyTime(this)
        transcribeHere.value = ChargingJob.transcribeHere(this)
        theme.value = Appearance.choice(this)
        windows.value = TimeWindows.windows(this)
        readPlaces()
        read()
        setContent {
            val dark = isDark(theme.value)
            androidx.compose.runtime.SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            GoAheadTheme(dark) { App() }
        }
    }

    override fun onResume() {
        super.onResume()
        host.onStatus = { s ->
            main.post {
                status.value = s
                // The status comes every second while the pendant streams; the day it adds to
                // changes once per 30 s chunk, so it is read again at most that often.
                val now = System.currentTimeMillis()
                if (now - lastAudioRead > 30_000) readTranscripts()
            }
        }
        transcription.listen(onTranscription)
        tStatus.value = transcription.status
        DriveCopy.listen(onDrive)
        drive.value = DriveCopy.state(this)
        DriveJob.schedule(this)
        Mic.listen(onMic)
        mic.value = Mic.state
        // A process killed mid-recording would have left the pendant paused: put it back.
        if (!Mic.state.recording) Mic.restorePendant(this)
        transcribeHere.value = ChargingJob.transcribeHere(this)
        readPlaces()
        read()
        readTranscripts(full = true)
        readDisk()
        // The gate hears in batches (0.12.0): the last minutes are heard now that someone looks.
        SpeechMarker.soon(this)
        PendantService.sync(this)
    }

    override fun onPause() {
        host.onStatus = null
        transcription.unlisten(onTranscription)
        DriveCopy.unlisten(onDrive)
        Mic.unlisten(onMic)
        super.onPause()
    }

    /**
     * Today, the day on screen and the list of days, read off the main thread. Past days are
     * summed once and kept: only today grows. What used to be here read every day's chunks and
     * transcripts every few seconds, which is what made the app slow and warm (2026-12-06).
     */
    private fun readTranscripts(extra: String? = null, full: Boolean = false) {
        lastAudioRead = System.currentTimeMillis()
        val want = listOfNotNull(today(), shownDay.value, extra, opened.value?.first).distinct()
        val transcribe = transcribeHere.value
        val before = pending.value
        io.execute {
            val store = host.store
            val allDays = (synchronized(store) { store.days() } + transcription.transcripts.days()).distinct().sortedDescending()
            val records = want.associateWith { Days.read(this, it) }
            val todayKey = today()
            val list = allDays.map { day ->
                val ms = records[day]?.recordedMs ?: synchronized(pastRecorded) {
                    if (day == todayKey) null else pastRecorded[day]
                } ?: synchronized(store) { store.recordedMs(day) }.also { ms ->
                    if (day != todayKey) synchronized(pastRecorded) { pastRecorded[day] = ms }
                }
                day to ms
            }
            // What waits for transcription on every day is summed only when asked (on opening the
            // app and when a run starts or ends); in between only the days read here change.
            val waiting = when {
                !transcribe -> mapOf(todayKey to (records[todayKey]?.waiting?.sumOf { it.durationMs } ?: 0L))
                full -> transcription.pending().toMap()
                else -> before + want.associateWith { transcription.pendingMs(it) }
            }.filterValues { it > 0 }
            val model = transcription.models.ready() || transcription.models.bundled()
            val marks = DriveCopy.marks(this)
            val place = PlaceNow(
                on = Places.enabled(this),
                last = Places.of(this).log.places(todayKey).lastOrNull(),
                uploadedAt = marks.uploadedAt(todayKey, getString(R.string.places_csv_name)),
            )
            val dropped = synchronized(store) { store.dropped }
            val low = store.lowOnSpace()
            main.post {
                // Days read earlier stay (a search or the calendar may point at them); a purge clears them.
                loaded.value = loaded.value + records
                days.value = list
                pending.value = waiting
                modelAvailable.value = model
                uploads.value = marks
                placeNow.value = place
                this.dropped.value = dropped
                lowSpace.value = low
            }
        }
    }

    /** Every day's transcribed conversations, for Search only, read once per visit to the tab. */
    private fun readSearchIndex() {
        io.execute {
            val split = ConversationOptions.splitMs(this)
            val ends = synchronized(host.store) { host.store.conversationEnds() }
            val t = transcription.transcripts
            val index = t.days().associateWith { Conversations.of(t.segments(it), ends, split) }
            main.post { searchIndex.value = index }
        }
    }

    private fun today(): String = LocalDate.now().toString()

    private fun transcribeNow() {
        TranscribeService.start(this)
    }

    /** A row of the Today list: a transcribed conversation, or audio not transcribed yet. */
    private data class Item(val day: String, val startMs: Long, val endMs: Long, val conversation: Conversation?) {
        val key get() = day to startMs
        val durationMs get() = endMs - startMs
    }

    /** A day's rows, newest first, whatever the hours filter says. */
    private fun rows(day: String): List<Item> {
        val r = loaded.value[day] ?: return emptyList()
        return (r.conversations.map { Item(day, it.startMs, it.endMs, it) } +
            r.waiting.map { Item(day, it.startMs, it.endMs, null) })
            .sortedByDescending { it.startMs }
    }

    /** A day's rows the hours filter lets through ([TimeWindow]); all of them when there is none. */
    private fun items(day: String): List<Item> {
        val hours = hoursFilter.value ?: return rows(day)
        val zone = ZoneId.systemDefault()
        return rows(day).filter { hours.overlaps(it.startMs, it.endMs, zone) }
    }

    // A conversation opens from Transcripts, from Search and from the calendar, so it is found
    // among every row of its day and not only among the ones a filter is letting through.
    private fun item(key: Pair<String, Long>?): Item? =
        key?.let { (day, start) -> rows(day).firstOrNull { it.startMs == start } }

    private fun open(day: String, startMs: Long) {
        opened.value = day to startMs
        if (day !in loaded.value) readTranscripts(day)
    }

    private fun showDay(day: String) {
        shownDay.value = day
        if (day !in loaded.value) readTranscripts(day)
    }

    private fun selectedItems(): List<Item> =
        loaded.value.keys.flatMap { rows(it) }.filter { isPicked(it) }.sortedBy { it.startMs }

    /** Where a row's audio is with respect to Drive (2026-12-06), as its coloured bar. */
    private enum class Upload { NONE, RECORDING, PENDING, DONE, FAILED }

    private fun upload(item: Item): Upload {
        val now = System.currentTimeMillis()
        // Still open: the newest conversation of today, ended less than the split ago (0.8.0).
        if (item.day == today() && now - item.endMs < splitMinutes.intValue * 60_000L &&
            rows(item.day).maxOfOrNull { it.endMs } == item.endMs
        ) return Upload.RECORDING
        val d = drive.value
        if (!d.on) return Upload.NONE
        val name = driveBase(item) + ".ogg"
        val marks = uploads.value
        if (marks.uploaded(item.day, name)) return Upload.DONE
        if (marks.failed(item.day, name)) return Upload.FAILED
        // Still being recorded: no mark until it has closed.
        if (now - item.endMs < splitMinutes.intValue * 60_000L) return Upload.NONE
        val due = now - item.endMs > (splitMinutes.intValue + uploadMinutes.intValue) * 60_000L + 5 * 60_000L
        return if (due && (d.failed || d.needsSignIn)) Upload.FAILED else Upload.PENDING
    }

    /**
     * The name of [item]'s files in Drive: the name its audio already has there when it went up
     * before its text (0.9.0), otherwise the minute it started, as the export names it.
     */
    private fun driveBase(item: Item): String {
        val zone = ZoneId.systemDefault()
        val fallback = item.conversation?.let { Export.baseName(it, zone) } ?: Export.baseName(item.startMs, zone)
        return uploads.value.base(item.day, item.startMs, item.endMs, fallback)
    }

    /** The user asked to try [item]'s upload again from its status map (0.9.0). */
    private fun retryUpload(item: Item) {
        val base = driveBase(item)
        retried.value = item.key
        io.execute {
            DriveCopy.retry(this, item.day, listOf("$base.ogg", "$base.txt", "$base.srt"))
            main.post { readTranscripts() }
        }
    }

    private fun isPicked(item: Item): Boolean =
        selected.value.any { it.first < item.endMs && it.last > item.startMs }

    private fun toggle(item: Item) {
        selected.value = if (isPicked(item)) selected.value.filterNot { it.first < item.endMs && it.last > item.startMs }.toSet()
        else selected.value + setOf(item.startMs..item.endMs)
    }

    private fun stopSelecting() {
        selecting.value = false
        selected.value = emptySet()
    }

    // -- export --------------------------------------------------------------------------

    private fun exportDir(): File = File(cacheDir, "export").apply {
        deleteRecursively()
        mkdirs()
    }

    private fun uri(f: File): Uri = FileProvider.getUriForFile(this, "$packageName.export", f)

    /**
     * [items] as one file: the audio as one Ogg (silence filled inside each piece, nothing
     * between pieces), or the text of the transcribed ones as `.txt` and `.srt` timed on that
     * same audio.
     */
    private fun export(items: List<Item>, audio: Boolean) {
        if (items.isEmpty()) return
        io.execute {
            val zone = ZoneId.systemDefault()
            val chunks = synchronized(host.store) { items.map { it.day }.distinct().flatMap { host.store.chunks(it) } }
            val groups = Export.groups(items.map { it.startMs to it.endMs }, chunks)
            val single = items.singleOrNull()?.conversation
            val base = if (single != null) Export.baseName(single, zone)
                else Export.baseName(items.minOf { it.startMs }, items.maxOf { it.endMs }, zone)
            val dir = exportDir()
            // One file unless it would pass what the user's assistant reads (50 MB, 9 h).
            val parts = Export.parts(groups)
            val said = items.mapNotNull { it.conversation }
            val files = mutableListOf<File>()
            parts.forEachIndexed { i, part ->
                val name = if (parts.size == 1) base else base + getString(R.string.export_part_suffix, i + 1, parts.size)
                if (audio) {
                    files += File(dir, "$name.ogg").apply { outputStream().buffered().use { Export.joinOgg(part, it) } }
                } else {
                    val heard = Export.said(said, part)
                    val joined = Export.layout(part)
                    files += File(dir, "$name.txt").apply { writeText(Export.txt(heard, zone)) }
                    files += File(dir, "$name.srt").apply { writeText(Export.srt(heard, joined)) }
                }
            }
            placesText(items, zone)?.let { text ->
                files += File(dir, base + getString(R.string.places_file_suffix) + ".txt").apply { writeText(text) }
            }
            // The same places as their own `hora,lat,lon` file, which is what an assistant reads
            // beside the audio without the text (asked for on 2026-12-02).
            if (Places.enabled(this)) {
                Places.of(this).log.csvBetween(items.minOf { it.startMs }, items.maxOf { it.endMs })?.let { csv ->
                    files += File(dir, base + getString(R.string.places_file_suffix) + ".csv").apply { writeText(csv) }
                }
            }
            val type = when {
                files.size > 1 && files.any { it.name.endsWith(".ogg") } && files.any { it.name.endsWith(".txt") } -> "*/*"
                audio -> "audio/ogg"
                else -> "text/*"
            }
            main.post { share(files, type) }
        }
    }

    /**
     * Where each exported piece started, as its own file: coordinates and a Google Maps link,
     * which is what the user asked to be able to hand over beside the audio without the text.
     * Null when the user never turned it on, or when no fix is near any of these pieces.
     */
    private fun placesText(items: List<Item>, zone: ZoneId): String? {
        if (!Places.enabled(this)) return null
        val log = Places.of(this).log
        val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone)
        var known = 0
        val lines = items.sortedBy { it.startMs }.map { item ->
            val at = stamp.format(java.time.Instant.ofEpochMilli(item.startMs))
            val place = log.nearest(item.startMs)
            if (place == null) {
                getString(R.string.places_unknown, at)
            } else {
                known++
                getString(R.string.places_line, at, place.coordinates(), Math.round(place.metres), place.mapsLink())
            }
        }
        if (known == 0) return null
        return getString(R.string.places_file_title) + "\n\n" + lines.joinToString("\n") + "\n"
    }

    /**
     * Builds [item]'s audio as a private Ogg (the same join as the export, never shared) and
     * hands back a player on the main thread, unless the screen closed first.
     */
    private fun preparePlayer(item: Item, closed: () -> Boolean, ready: (ConversationPlayer) -> Unit) {
        io.execute {
            val chunks = synchronized(host.store) { host.store.chunks(item.day) }
            val groups = Export.groups(listOf(item.startMs to item.endMs), chunks)
            if (groups.isEmpty()) return@execute
            val dir = File(cacheDir, "play").apply { deleteRecursively(); mkdirs() }
            val file = File(dir, "${item.startMs}.ogg")
            val joined = file.outputStream().buffered().use { Export.joinOgg(groups, it) }
            val player = runCatching { ConversationPlayer(file, joined.offsetOf(item.startMs), item.durationMs) }.getOrNull()
            main.post {
                when {
                    player == null -> file.delete()
                    closed() -> player.release()
                    else -> ready(player)
                }
            }
        }
    }

    private fun share(files: List<File>, type: String) {
        val uris = ArrayList(files.map { uri(it) })
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        send.setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, null))
    }

    // -- Google Drive copy ----------------------------------------------------------------

    /** Turning the copy on asks Google for `drive.file`; the first time, Google shows its consent screen. */
    private fun flipDrive(on: Boolean) {
        driveMessage.value = null
        if (!on) {
            DriveCopy.turnOff(this)
            return
        }
        Identity.getAuthorizationClient(this).authorize(DriveCopy.request())
            .addOnSuccessListener { r ->
                val pending = r.pendingIntent
                if (r.hasResolution() && pending != null) {
                    authorizeDrive.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                } else {
                    driveAuthorized(r)
                }
            }
            .addOnFailureListener { driveMessage.value = getString(R.string.drive_not_connected) }
    }

    /** «Upload now» on Today: any network, no waiting (0.12.0). */
    private fun uploadNow() {
        uploadOffline.value = getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork == null
        DriveJob.force(this)
    }

    private fun driveAuthorized(r: AuthorizationResult) {
        if (r.accessToken == null || !r.grantedScopes.contains(DriveCopy.SCOPE)) {
            driveMessage.value = getString(R.string.drive_not_connected)
            return
        }
        DriveCopy.turnOn(this)
    }

    // -- the phone's own microphone --------------------------------------------------------

    /** «Record with this phone»: asks for the microphone the first time, then records. */
    private fun flipMic(on: Boolean) {
        micMessage.value = null
        if (!on) {
            MicService.stop(this)
            return
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            askMicrophone.launch(android.Manifest.permission.RECORD_AUDIO)
            return
        }
        startMic()
    }

    private fun startMic() {
        if (!MicRecorder.encoderAvailable()) {
            micMessage.value = getString(R.string.mic_failed)
            return
        }
        MicService.start(this)
    }

    // -- where it was recorded --------------------------------------------------------------

    private fun flipPlaces(on: Boolean) {
        placesMessage.value = null
        if (!on) {
            Places.setEnabled(this, false)
            readPlaces()
            PendantService.sync(this)
            return
        }
        if (!Places.granted(this)) {
            askPlaces.launch(Places.PERMISSIONS.toTypedArray())
            return
        }
        Places.setEnabled(this, true)
        readPlaces()
        PendantService.sync(this)
        // One fix now, so the switch has something to show instead of waiting for the next
        // conversation to start.
        testPlace()
    }

    /** The switch as the user left it, and what it has produced, which the screen owes him. */
    private fun readPlaces() {
        savePlaces.value = Places.asked(this)
        placesStatus.value = Places.of(this).status()
        placesEvery.intValue = Places.everyMinutes(this)
        placesMode.value = Places.mode(this)
        keepAwake.value = ignoringBattery()
    }

    /** «Probar ahora»: one fix, and the reason in plain words when there is none. */
    private fun testPlace() {
        placesMessage.value = null
        Places.of(this).sample(force = true) { reason ->
            main.post {
                placesMessage.value = when (reason) {
                    Places.Reason.OK -> null
                    Places.Reason.NO_PERMISSION -> getString(R.string.places_denied)
                    Places.Reason.LOCATION_OFF -> getString(R.string.places_location_off)
                    Places.Reason.NO_FIX -> getString(R.string.places_no_fix)
                }
                readPlaces()
            }
        }
    }

    // -- transcription on this phone, and keeping the recording alive -----------------------

    private fun flipTranscribeHere(on: Boolean) {
        ChargingJob.setTranscribeHere(this, on)
        transcribeHere.value = on
        if (!on) transcription.cancel()
        // «The text stays here» was said with transcription on, and it no longer holds for the
        // audio still waiting for it: the automatic deletion stops until the user agrees again.
        val keep = DriveCopy.state(this).keepDays
        if (!on && keep > 0) {
            DriveCopy.setKeepDays(this, 0)
            confirmingKeep.value = keep
        }
        // The days read so far were split by the other source (segments or the speech gate).
        loaded.value = emptyMap()
        readTranscripts(full = true)
    }

    private fun ignoringBattery(): Boolean =
        getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) ?: true

    /** Android's own screen: without this, some phones put the recording to sleep. */
    private fun askKeepAwake() {
        val ask = Intent(
            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            android.net.Uri.parse("package:$packageName"),
        )
        if (runCatching { startActivity(ask) }.isFailure) {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    /** «Detener y cerrar»: the recording stops for good and the window goes away. */
    private fun stopAndClose() {
        PendantService.stop(this)
        enabled.value = false
        finishAndRemoveTask()
    }

    // -- what is on the phone, and letting go of it ------------------------------------------

    private fun readDisk() {
        io.execute {
            val summary = synchronized(host.store) { Purge.onDisk(host.store) }
            main.post { onDisk.value = summary }
        }
    }

    private fun askPurgeOlderThan(months: Int) =
        askPurge { days -> Purge.before(days, LocalDate.now().minusMonths(months.toLong())) }

    private fun askPurgeBetween(from: LocalDate, to: LocalDate) =
        askPurge { days -> Purge.between(days, from, to) }

    /** Weighs what those dates hold and asks; nothing is deleted before the dialog answers. */
    private fun askPurge(pick: (List<String>) -> List<String>) {
        purgeMessage.value = null
        io.execute {
            val taken = synchronized(host.store) {
                Purge.weigh(pick((host.store.days() + transcription.transcripts.days()).distinct()), host.store)
            }
            val missing = DriveCopy.missing(this, taken.days)
            main.post {
                purgeMissing.value = missing
                if (taken.days.isEmpty()) purgeMessage.value = getString(R.string.storage_nothing_there)
                else confirmingPurge.value = taken
            }
        }
    }

    /** Only the days that are all in Drive; the others stay on the phone (0.12.0). */
    private fun purgeSafe(taken: Purge.Taken) {
        val safe = taken.days - purgeMissing.value.orEmpty().toSet()
        confirmingPurge.value = null
        if (safe.isNotEmpty()) purge(Purge.Taken(safe, 0L))
    }

    private fun purge(taken: Purge.Taken) {
        confirmingPurge.value = null
        // A run holding one of these days would keep writing a transcript for audio that is gone.
        transcription.cancel()
        stopSelecting()
        io.execute {
            DriveCopy.freed(this, taken.days)
            val gone = synchronized(host.store) { Purge.delete(taken.days, host.store, transcription.transcripts) }
            DriveCopy.freed(this, gone.days)
            val places = Places.of(this).log
            gone.days.forEach { places.deleteDay(it) }
            main.post {
                purgeMessage.value = if (gone.days.size == 1) getString(R.string.storage_deleted_one, Purge.size(gone.bytes))
                else getString(R.string.storage_deleted, gone.days.size, Purge.size(gone.bytes))
                loaded.value = loaded.value - gone.days.toSet()
                synchronized(pastRecorded) { gone.days.forEach { pastRecorded.remove(it) } }
                if (shownDay.value in gone.days) shownDay.value = today()
                searchIndex.value = null
                readTranscripts(full = true)
                readDisk()
            }
        }
    }

    private fun read() {
        enabled.value = host.settings.enabled
        holdMutes.value = host.settings.holdMutes
        cap.value = host.settings.muteCapMinutes
        ledLevel.intValue = host.settings.ledLevel
        vibratePendant.value = host.settings.vibratePendant
        bluetoothSaver.value = host.settings.bluetoothSaver
        offlineSync.value = host.settings.offlineSync
        vibratePhone.value = host.settings.vibratePhone
        singleTap.value = host.settings.singleTap
        tapAppLabel.value = host.settings.tapPackage?.let { appLabel(it) }
        canOverlay.value = android.provider.Settings.canDrawOverlays(this)
        pauseWindows.value = PauseWindows.windows(this)
        splitMinutes.intValue = ConversationOptions.splitMinutes(this)
        uploadMinutes.intValue = ConversationOptions.uploadMinutes(this)
        status.value = host.status
        counts()
    }

    /** The pendant's name and pin; the days and their amounts are [readTranscripts]'s, off the main thread. */
    private fun counts() {
        pendantName.value = host.settings.deviceName ?: DEFAULT_PENDANT_NAME
        pinned.value = host.settings.address?.let { address ->
            host.settings.deviceName?.let { "$it · $address" } ?: address
        }
    }

    private fun flip(on: Boolean) {
        message.value = null
        if (on && !host.settings.granted()) {
            ask.launch(permissions.toTypedArray())
            return
        }
        setEnabled(on)
    }

    private fun setEnabled(on: Boolean) {
        host.settings.enabled = on
        enabled.value = on
        PendantService.sync(this)
    }

    private fun forget() {
        confirmingForget.value = false
        host.forget()
        enabled.value = false
        pinned.value = null
        PendantService.sync(this)
    }

    // -- shell ---------------------------------------------------------------------------

    private enum class Tab(val label: Int, val icon: Int) {
        TODAY(R.string.tab_today, R.drawable.ic_home),
        TRANSCRIPTS(R.string.tab_transcripts, R.drawable.ic_transcripts),
        SEARCH(R.string.tab_search, R.drawable.ic_search),
        SETTINGS(R.string.tab_settings, R.drawable.ic_settings),
    }

    /** A day the calendar asked to select whole, once it has been read. */
    private val selectWhenRead = mutableStateOf<String?>(null)

    @Composable
    private fun App() {
        if (linkRecords.value != null) {
            BackHandler { linkRecords.value = null }
            LinksScreen(linkRecords.value.orEmpty())
            return
        }
        val open = item(opened.value)
        if (open != null) {
            BackHandler { opened.value = null }
            ConversationScreen(open)
            return
        }
        if (calendar.value) {
            BackHandler { calendar.value = false }
            CalendarScreen(
                recorded = days.value.toMap(),
                duration = { ms -> duration(ms) },
                onBack = { calendar.value = false },
                onOpen = { day ->
                    showDay(day)
                    tab.value = Tab.TRANSCRIPTS
                    calendar.value = false
                },
                onSelect = { day ->
                    showDay(day)
                    selecting.value = true
                    selectWhenRead.value = day
                    tab.value = Tab.TRANSCRIPTS
                    calendar.value = false
                },
            )
            return
        }
        if (editingFilters.value) {
            BackHandler { editingFilters.value = false }
            FiltersScreen()
            return
        }
        // The calendar's «select this day» lands once the day is read.
        val pick = selectWhenRead.value
        if (pick != null && pick in loaded.value) {
            LaunchedEffect(pick) {
                items(pick).filter { !isPicked(it) }.forEach { toggle(it) }
                selectWhenRead.value = null
            }
        }
        if (selecting.value) BackHandler { stopSelecting() }
        Scaffold(
            containerColor = Palette.Paper,
            bottomBar = {
                if (selecting.value && tab.value == Tab.TRANSCRIPTS) SelectionBar() else NavigationBar(containerColor = Palette.NavBar) {
                    for (t in Tab.entries) {
                        NavigationBarItem(
                            selected = tab.value == t,
                            onClick = {
                                tab.value = t
                                if (t == Tab.SEARCH) readSearchIndex()
                            },
                            icon = { Icon(painterResource(t.icon), contentDescription = null, modifier = Modifier.size(22.dp)) },
                            label = { Text(stringResource(t.label), style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Palette.AccentDark,
                                selectedTextColor = Palette.Ink,
                                indicatorColor = Palette.AccentSoft,
                                unselectedIconColor = Palette.Muted,
                                unselectedTextColor = Palette.Muted,
                            ),
                        )
                    }
                }
            },
        ) { padding ->
            when (tab.value) {
                Tab.TODAY -> Page(padding) { Today() }
                Tab.TRANSCRIPTS -> Page(padding) { Transcripts() }
                Tab.SEARCH -> Page(padding) { Search() }
                Tab.SETTINGS -> Page(padding) { Settings() }
            }
        }
        if (confirmingForget.value) ForgetDialog()
        if (pickingApp.value) AppPicker()
        confirmingKeep.value?.let { k -> KeepDialog(k) }
        confirmingPurge.value?.let { taken ->
            PurgeDialog(
                taken, purgeMissing.value, { day -> shortDate(day) },
                onCancel = { confirmingPurge.value = null },
                onDelete = { purge(taken) },
                onDeleteSafe = { purgeSafe(taken) },
            )
        }
        if (askingWindow.value) {
            val custom = stringResource(R.string.window_custom_name)
            CustomWindowDialog(
                start = hoursFilter.value ?: TimeWindow(stringResource(R.string.window_custom_name), 9 * 60, 18 * 60),
                onDismiss = { askingWindow.value = false },
                onPick = { picked ->
                    // It starts from whatever range was chosen, but it is not that range.
                    hoursFilter.value = picked.copy(name = custom)
                    askingWindow.value = false
                },
            )
        }
        if (showingInfo.value) InfoDialog()
    }

    @Composable
    private fun Page(padding: PaddingValues, content: @Composable ColumnScope.() -> Unit) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }

    // -- Today: the controls and the day in numbers (2026-12-06) ---------------------------

    @Composable
    private fun Today() {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.tab_today), style = MaterialTheme.typography.headlineLarge)
            Text(longDate(System.currentTimeMillis()), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
        }
        StatusCard(status.value)
        Controls()
        message.value?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Error) }
        micMessage.value?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Error) }
        if (mic.value.failed) Text(stringResource(R.string.mic_failed), style = MaterialTheme.typography.bodyMedium, color = Palette.Error)
        status.value.codecRefusal?.let {
            Text(stringResource(it.message, it.codec, Omi.OPUS_20MS), style = MaterialTheme.typography.bodyMedium, color = Palette.Error)
        }
        if (lowSpace.value) Text(stringResource(R.string.low_space), style = MaterialTheme.typography.bodyMedium, color = Palette.Error)
        TranscriptionLine()
        Summary()
        PlaceCard()
    }

    /**
     * Where the phone last said it was today, and when the day's place file last reached Drive
     * (asked for on 2026-12-07): the same numbers the export carries, at a glance.
     */
    @Composable
    private fun PlaceCard() {
        val p = placeNow.value ?: return
        Card {
            Text(stringResource(R.string.place_title), style = MaterialTheme.typography.titleMedium, color = Palette.Ink)
            if (!p.on) {
                Text(stringResource(R.string.place_off), style = MaterialTheme.typography.bodyMedium, color = Palette.Meta)
                return@Card
            }
            val last = p.last
            Text(
                if (last == null) stringResource(R.string.place_none)
                else stringResource(R.string.place_last, String.format(Locale.US, "%.4f, %.4f", last.latitude, last.longitude), clock(last.atMs)),
                style = MaterialTheme.typography.bodyMedium,
                color = if (last == null) Palette.Meta else Palette.Ink,
            )
            if (drive.value.on) {
                Text(
                    if (p.uploadedAt > 0) stringResource(R.string.place_uploaded, clock(p.uploadedAt))
                    else stringResource(R.string.place_not_uploaded),
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.Meta,
                )
            }
        }
    }

    /**
     * The three things the user does from Today, as one row of small buttons (asked for on
     * 2026-12-06): the pendant, the phone's microphone and «Transcribe now». What each one
     * means lives behind the ⓘ, not on the screen.
     */
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    @Composable
    private fun Controls() {
        val s = status.value
        val on = enabled.value
        val m = mic.value
        val t = tStatus.value
        val waiting = pending.value.values.sum()
        val canTranscribe = transcribeHere.value && modelAvailable.value && waiting > 0 && t.phase == TranscriptionHost.Phase.IDLE
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                !on -> SmallButton(stringResource(R.string.action_turn_on_pendant), filled = true) { flip(true) }
                s.mutedUntil != null -> SmallButton(stringResource(R.string.resume_recording), filled = true) { host.unmute() }
                else -> SmallButton(stringResource(R.string.action_pause_pendant)) { flip(false) }
            }
            if (m.recording) SmallButton(stringResource(R.string.action_phone_mic_stop), filled = true) { flipMic(false) }
            else SmallButton(stringResource(R.string.action_phone_mic)) { flipMic(true) }
            if (canTranscribe) SmallButton(stringResource(R.string.transcribe_now)) { transcribeNow() }
            IconButton(onClick = { showingInfo.value = true }, modifier = Modifier.size(36.dp)) {
                Icon(painterResource(R.drawable.ic_info), contentDescription = stringResource(R.string.more_info), tint = Palette.AccentLine, modifier = Modifier.size(20.dp))
            }
        }
        if (m.recording) {
            // Inside a pause schedule the mic keeps listening but files nothing (MicService).
            val until = PauseWindows.endOf(pauseWindows.value, System.currentTimeMillis(), ZoneId.systemDefault())
            val line = if (until != null) stringResource(R.string.status_scheduled, clock(until))
            else stringResource(R.string.mic_recording_for, elapsed(m.heardMs))
            Text(line, style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
        }
    }

    @Composable
    private fun SmallButton(label: String, filled: Boolean = false, onClick: () -> Unit) {
        val padding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
        if (filled) {
            Button(
                onClick = onClick,
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent),
                contentPadding = padding,
                modifier = Modifier.height(36.dp),
            ) { Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
        } else {
            OutlinedButton(
                onClick = onClick,
                border = BorderStroke(1.dp, Palette.AccentLine),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.AccentDark),
                contentPadding = padding,
                modifier = Modifier.height(36.dp),
            ) { Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
        }
    }

    /** What the buttons do, in the words the old cards carried on screen. */
    @Composable
    private fun InfoDialog() {
        AlertDialog(
            onDismissRequest = { showingInfo.value = false },
            containerColor = Palette.Card,
            title = { Text(stringResource(R.string.info_title), style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    InfoItem(R.string.action_pause_pendant, R.string.info_pendant)
                    InfoItem(R.string.action_phone_mic, R.string.mic_note)
                    InfoItem(
                        if (transcribeHere.value) R.string.transcribe_now else R.string.info_transcription_off,
                        when {
                            !transcribeHere.value -> R.string.transcribe_here_off_note
                            anyTime.value -> R.string.transcribe_note_any_time
                            else -> R.string.transcribe_note
                        },
                    )
                    Text(stringResource(R.string.service_note), style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
                }
            },
            confirmButton = { TextButton(onClick = { showingInfo.value = false }) { Text(stringResource(R.string.ok), color = Palette.AccentDark) } },
        )
    }

    /** One button's name over what it does. */
    @Composable
    private fun InfoItem(label: Int, body: Int) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium)
        }
    }

    /** A transcription run in one line and its bar; nothing when there is nothing to say. */
    @Composable
    private fun TranscriptionLine() {
        if (!transcribeHere.value) return
        val t = tStatus.value
        val running = t.phase != TranscriptionHost.Phase.IDLE
        when {
            t.phase == TranscriptionHost.Phase.PREPARING_MODEL -> Card {
                Text(stringResource(R.string.preparing_model), style = MaterialTheme.typography.bodyMedium, color = Palette.Ink)
                Progress(if (t.totalMs > 0) t.doneMs.toFloat() / t.totalMs else null)
            }
            running -> Card {
                Text(
                    if (t.totalMs > 0) stringResource(R.string.transcribing_title) + " · " + stringResource(R.string.transcribing_progress, duration(t.doneMs), duration(t.totalMs))
                    else stringResource(R.string.transcribing_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.Ink,
                )
                Progress(if (t.totalMs > 0) t.doneMs.toFloat() / t.totalMs else null)
            }
            !modelAvailable.value -> Text(stringResource(R.string.model_missing), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            t.failed -> Text(stringResource(R.string.transcription_failed), style = MaterialTheme.typography.bodySmall, color = Palette.Error)
        }
    }

    /**
     * Today in numbers (asked for on 2026-12-06): how much was recorded, how many
     * conversations, and how many are in Drive, waiting or failed — the same marks the list
     * shows, counted.
     */
    @Composable
    private fun Summary() {
        val day = today()
        val list = rows(day)
        val recorded = loaded.value[day]?.recordedMs ?: days.value.firstOrNull { it.first == day }?.second ?: 0L
        Card {
            Text(stringResource(R.string.summary_title), style = MaterialTheme.typography.titleMedium, color = Palette.Ink)
            if (recorded == 0L && list.isEmpty()) {
                Text(stringResource(R.string.no_audio_yet), style = MaterialTheme.typography.bodyMedium, color = Palette.Meta)
            } else {
                val count = if (list.size == 1) stringResource(R.string.summary_conversation_one) else stringResource(R.string.summary_conversations, list.size)
                Text(stringResource(R.string.summary_recorded, duration(recorded)) + " · " + count, style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
                val waiting = pending.value[day] ?: 0L
                if (transcribeHere.value && waiting > 0) {
                    Text(stringResource(R.string.summary_waiting, duration(waiting)), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                }
                if (drive.value.on) {
                    val d = drive.value
                    val marks = list.map { upload(it) }
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Tally(Palette.Ok, marks.count { it == Upload.DONE }, stringResource(R.string.summary_uploaded))
                        Tally(Palette.Pending, marks.count { it == Upload.PENDING }, stringResource(R.string.summary_pending))
                        Tally(Palette.Failed, marks.count { it == Upload.FAILED }, stringResource(R.string.summary_failed))
                    }
                    if (d.running) {
                        Text(stringResource(R.string.drive_copying), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                    } else if (!d.needsSignIn) {
                        SmallButton(stringResource(R.string.upload_now)) { uploadNow() }
                        Text(
                            stringResource(if (uploadOffline.value) R.string.upload_now_offline else R.string.upload_now_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = Palette.Meta,
                        )
                    }
                }
                TextButton(
                    onClick = {
                        showDay(day)
                        tab.value = Tab.TRANSCRIPTS
                    },
                    contentPadding = PaddingValues(0.dp),
                ) { Text(stringResource(R.string.summary_see_all), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark) }
            }
        }
    }

    @Composable
    private fun Tally(color: Color, count: Int, label: String) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.foundation.layout.Box(Modifier.width(4.dp).height(16.dp).background(color, RoundedCornerShape(2.dp)))
            Text("$count", style = MaterialTheme.typography.titleMedium, color = Palette.Ink)
            Text(label, style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
        }
    }

    // -- Transcripts: one day at a time (2026-12-06) -----------------------------------------

    @Composable
    private fun Transcripts() {
        val day = shownDay.value
        val all = days.value.map { it.first }
        // Days with something recorded, newest first; the arrows walk them.
        val older = all.firstOrNull { it < day }
        val newer = all.lastOrNull { it > day } ?: today().takeIf { it > day }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.tab_transcripts), style = MaterialTheme.typography.headlineLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { calendar.value = true }) {
                Icon(painterResource(R.drawable.ic_calendar), contentDescription = stringResource(R.string.calendar), tint = Palette.AccentLine, modifier = Modifier.size(24.dp))
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { older?.let { showDay(it) } }, enabled = older != null) {
                Icon(painterResource(R.drawable.ic_previous), contentDescription = stringResource(R.string.day_previous), tint = if (older != null) Palette.AccentLine else Palette.Track, modifier = Modifier.size(24.dp))
            }
            val list = items(day)
            val recorded = if (hoursFilter.value == null) loaded.value[day]?.recordedMs ?: 0L else list.sumOf { it.durationMs }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(dayLabel(day), style = MaterialTheme.typography.titleMedium, color = Palette.Ink)
                if (recorded > 0) Text(stringResource(R.string.day_recorded, duration(recorded)), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            }
            IconButton(onClick = { newer?.let { showDay(it) } }, enabled = newer != null) {
                Icon(painterResource(R.drawable.ic_forward), contentDescription = stringResource(R.string.day_next), tint = if (newer != null) Palette.AccentLine else Palette.Track, modifier = Modifier.size(24.dp))
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { HoursRow() }
            IconButton(onClick = { editingFilters.value = true }) {
                Icon(painterResource(R.drawable.ic_settings), contentDescription = stringResource(R.string.filters_edit), tint = Palette.AccentLine, modifier = Modifier.size(20.dp))
            }
        }
        val list = items(day)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.conversations))
            Spacer(Modifier.weight(1f))
            if (selecting.value && list.isNotEmpty()) {
                val all2 = list.all { isPicked(it) }
                TextButton(onClick = { list.filter { isPicked(it) == all2 }.forEach { toggle(it) } }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(stringResource(if (all2) R.string.unselect_day else R.string.select_day), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                }
            }
            if (rows(day).isNotEmpty()) {
                TextButton(onClick = { if (selecting.value) stopSelecting() else selecting.value = true }) {
                    Text(stringResource(if (selecting.value) R.string.cancel else R.string.select), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (i in list) ItemRow(i)
            if (list.isEmpty() && day in loaded.value) {
                Card {
                    Text(
                        stringResource(
                            when {
                                hoursFilter.value != null && rows(day).isNotEmpty() -> R.string.window_nothing
                                (loaded.value[day]?.recordedMs ?: 0L) > 0 -> R.string.no_speech_day
                                else -> R.string.day_empty
                            },
                        ),
                        style = MaterialTheme.typography.bodyLarge,
                        color = Palette.Meta,
                    )
                }
            }
        }
        if (dropped.value > 0) {
            Text(stringResource(R.string.dropped_fragments, dropped.value), style = MaterialTheme.typography.bodySmall, color = Palette.Error)
        }
    }

    /** The filter schedules, edited where they are used (moved out of Settings on 2026-12-06). */
    @Composable
    private fun FiltersScreen() {
        Column(
            Modifier
                .fillMaxSize()
                .background(Palette.Paper)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { editingFilters.value = false }) {
                    Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back), tint = Palette.Ink, modifier = Modifier.size(24.dp))
                }
                Text(stringResource(R.string.filters_title), style = MaterialTheme.typography.titleLarge, color = Palette.Ink)
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                WindowsCard(windows.value) { changed ->
                    windows.value = changed
                    TimeWindows.save(this@MainActivity, changed)
                    // The chip that was filtering may have just been edited or removed.
                    if (hoursFilter.value != null && changed.none { it == hoursFilter.value }) hoursFilter.value = null
                }
            }
        }
    }

    /**
     * The hours of the day, as chips: «Any time», the user's own, and one set right here. They
     * wrap onto a second line (0.8.0): in a scrolling row the last chip, «Other…», hid under the
     * edit icon and looked cut.
     */
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    @Composable
    private fun HoursRow() {
        val chosen = hoursFilter.value
        val kept = windows.value
        if (kept.isEmpty() && chosen == null) return
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Chip(selected = chosen == null, onClick = { hoursFilter.value = null }, label = stringResource(R.string.window_any))
            for (w in kept) {
                Chip(
                    selected = chosen?.name == w.name && chosen.fromMinute == w.fromMinute && chosen.toMinute == w.toMinute,
                    onClick = { hoursFilter.value = if (chosen == w) null else w },
                    label = w.name,
                )
            }
            // A range the user set here and now, which is not one of the kept ones.
            val own = chosen?.takeIf { one -> kept.none { it == one } }
            Chip(
                selected = own != null,
                onClick = { askingWindow.value = true },
                label = own?.let { "${it.name} ${it.label()}" } ?: stringResource(R.string.window_custom),
            )
        }
    }

    /** Green while it listens, white otherwise. Its one action is in the row below it. */
    @Composable
    private fun StatusCard(s: PendantBridge.Status) {
        val on = enabled.value
        val listening = on && s.mutedUntil == null && s.scheduledUntil == null && s.link == PendantBridge.Link.CONNECTED && s.ready
        val battery = s.battery?.let { level ->
            s.charging?.let { c ->
                stringResource(R.string.card_connected_battery_charge, pendantName.value, level, stringResource(if (c) R.string.charging else R.string.not_charging))
            } ?: stringResource(R.string.card_connected_battery, pendantName.value, level)
        }
        val title: String
        val detail: String?
        when {
            !on -> { title = stringResource(R.string.card_off); detail = null }
            s.mutedUntil != null -> {
                title = stringResource(R.string.status_muted)
                detail = stringResource(R.string.muted_until, clock(s.mutedUntil))
            }
            s.scheduledUntil != null -> {
                title = stringResource(R.string.card_paused_schedule)
                detail = stringResource(R.string.status_scheduled, clock(s.scheduledUntil))
            }
            listening -> {
                title = stringResource(R.string.card_listening)
                detail = battery ?: stringResource(R.string.card_connected, pendantName.value)
            }
            else -> {
                title = stringResource(PendantService.statusText(s))
                detail = when {
                    s.link == PendantBridge.Link.CONNECTED && s.discoveryGaveUp -> stringResource(R.string.pendant_gave_up, stringResource(R.string.use_pendant))
                    s.link == PendantBridge.Link.CONNECTED && s.discoveryAttempts > 1 -> stringResource(R.string.pendant_still_trying, s.discoveryAttempts)
                    else -> battery
                }
            }
        }
        val fill = if (listening) Palette.Accent else Palette.Card
        val ink = if (listening) Color.White else Palette.Ink
        val meta = if (listening) Palette.OnAccentMeta else Palette.Meta
        Row(
            Modifier
                .fillMaxWidth()
                .background(fill, RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(painterResource(R.drawable.ic_mic), contentDescription = null, tint = if (listening) Color.White else Palette.AccentLine, modifier = Modifier.size(28.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = ink)
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = meta) }
            }
        }
    }

    @Composable
    private fun Progress(fraction: Float?) {
        val mod = Modifier.fillMaxWidth().height(6.dp)
        if (fraction == null) {
            LinearProgressIndicator(modifier = mod, color = Palette.AccentLine, trackColor = Palette.AccentSoft)
        } else {
            LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = mod, color = Palette.AccentLine, trackColor = Palette.AccentSoft)
        }
    }

    /** A search hit: opens the conversation. */
    @Composable
    private fun ConversationRow(day: String, c: Conversation, highlight: String? = null) =
        ItemRow(Item(day, c.startMs, c.endMs, c), highlight, selectable = false)

    /**
     * «18:05 – 18:22 · 17 min» and the first words in quotes, or «not transcribed yet» for audio
     * the transcriber has not reached. A tap opens it; a long press, or a tap while selecting,
     * selects it.
     */
    @Composable
    private fun ItemRow(item: Item, highlight: String? = null, selectable: Boolean = true) {
        val picked = selectable && isPicked(item)
        val shape = RoundedCornerShape(14.dp)
        // The bar at its start says where its audio is (2026-12-06), and since 0.8.0 a word says
        // it too, in hues a colour-blind user tells apart: blue in Drive, orange pending,
        // magenta failed, violet while it is still being recorded.
        val mark = upload(item)
        val bar = when (mark) {
            Upload.DONE -> Palette.Ok
            Upload.PENDING -> Palette.Pending
            Upload.FAILED -> Palette.Failed
            Upload.RECORDING -> Palette.Recording
            Upload.NONE -> null
        }
        val said = when (mark) {
            Upload.DONE -> stringResource(R.string.upload_done)
            Upload.PENDING -> stringResource(R.string.upload_pending)
            Upload.FAILED -> stringResource(R.string.upload_failed)
            Upload.RECORDING -> stringResource(R.string.upload_recording)
            Upload.NONE -> null
        }
        val tag = when (mark) {
            Upload.DONE -> stringResource(R.string.upload_tag_done)
            Upload.PENDING -> stringResource(R.string.upload_tag_pending)
            Upload.FAILED -> stringResource(R.string.upload_tag_failed)
            Upload.RECORDING -> stringResource(R.string.upload_recording)
            Upload.NONE -> null
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(androidx.compose.foundation.layout.IntrinsicSize.Min)
                .clip(shape)
                .background(if (picked) Palette.AccentSoft else Palette.Card)
                .then(if (picked) Modifier.border(BorderStroke(1.5.dp, Palette.AccentLine), shape) else Modifier)
                .combinedClickable(
                    onClick = { if (selectable && selecting.value) toggle(item) else open(item.day, item.startMs) },
                    onLongClick = if (selectable) ({ selecting.value = true; toggle(item) }) else null,
                )
                .then(if (said != null) Modifier.semantics { stateDescription = said } else Modifier),
        ) {
            Box(Modifier.width(5.dp).fillMaxHeight().background(bar ?: Color.Transparent))
            Column(
                Modifier.weight(1f).padding(start = 11.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.time_range, clock(item.startMs), clock(item.endMs), duration(item.durationMs)),
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.Meta,
                        modifier = Modifier.weight(1f),
                    )
                    if (tag != null && bar != null) {
                        Text(
                            tag,
                            style = MaterialTheme.typography.labelSmall,
                            color = bar,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                }
                val c = item.conversation
                if (c != null) {
                    Text(
                        stringResource(R.string.quote_preview, snippet(c.text, highlight)),
                        style = MaterialTheme.typography.bodyLarge,
                        color = Palette.Ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(stringResource(R.string.audio_only), style = MaterialTheme.typography.bodyLarge, color = Palette.Meta)
                }
            }
        }
    }

    /** Replaces the tabs while selecting: how much is picked and the two exports. */
    @Composable
    private fun SelectionBar() {
        val items = selectedItems()
        Column(
            Modifier
                .fillMaxWidth()
                .background(Palette.NavBar)
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                if (items.isEmpty()) stringResource(R.string.select_hint)
                else stringResource(R.string.selected_summary, items.size, duration(items.sumOf { it.durationMs })),
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.Ink,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { export(items, audio = true) },
                    enabled = items.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text(stringResource(R.string.export_audio), style = MaterialTheme.typography.labelLarge) }
                OutlinedButton(
                    onClick = { export(items, audio = false) },
                    enabled = items.any { it.conversation != null },
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text(stringResource(R.string.export_text), style = MaterialTheme.typography.labelLarge, color = if (items.any { it.conversation != null }) Palette.Ink else Palette.Muted) }
            }
        }
    }

    /** One conversation: its segments with the time from its start, silences, and the two exports. */
    @Composable
    private fun ConversationScreen(item: Item) {
        val day = item.day
        val c = item.conversation
        val player = remember(item.key) { mutableStateOf<ConversationPlayer?>(null) }
        DisposableEffect(item.key) {
            var closed = false
            preparePlayer(item, { closed }) { player.value = it }
            onDispose {
                closed = true
                player.value?.release()
                player.value = null
            }
        }
        val seek = { atMs: Long -> player.value?.let { it.seek(atMs - item.startMs); it.play() }; Unit }
        Column(
            Modifier
                .fillMaxSize()
                .background(Palette.Paper)
                .statusBarsPadding(),
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { opened.value = null }) {
                    Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back), tint = Palette.Ink, modifier = Modifier.size(24.dp))
                }
                Column {
                    Text(stringResource(R.string.day_and_time, dayLabel(day), clock(item.startMs)), style = MaterialTheme.typography.titleLarge, color = Palette.Ink)
                    Text(
                        stringResource(if (c != null) R.string.conversation_meta else R.string.untranscribed_meta, duration(item.durationMs)),
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.Meta,
                    )
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                StatusMap(item)
                if (c == null) {
                    Text(stringResource(R.string.untranscribed_body), style = MaterialTheme.typography.bodyLarge, color = Palette.Meta)
                }
                var previousEnd = item.startMs
                for (seg in c?.segments.orEmpty()) {
                    val gap = seg.startMs - previousEnd
                    if (gap >= Conversations.SHOWN_GAP_MS) {
                        SegmentLine(previousEnd - item.startMs, stringResource(R.string.no_speech_gap, duration(gap, seconds = true)), Palette.Meta)
                    }
                    SegmentLine(seg.startMs - item.startMs, seg.text, Palette.Ink, onClick = { seek(seg.startMs) })
                    previousEnd = seg.endMs
                }
            }
            PlayerBar(player.value, ::elapsed, Modifier.padding(start = 16.dp, end = 12.dp, top = 8.dp))
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(onClick = { export(listOf(item), audio = true) }, modifier = Modifier.weight(1f).height(48.dp)) {
                    Text(stringResource(R.string.export_audio), style = MaterialTheme.typography.labelLarge, color = Palette.Ink)
                }
                if (c != null) {
                    OutlinedButton(onClick = { export(listOf(item), audio = false) }, modifier = Modifier.weight(1f).height(48.dp)) {
                        Text(stringResource(R.string.export_text), style = MaterialTheme.typography.labelLarge, color = Palette.Ink)
                    }
                }
            }
        }
    }

    /** How far along a step of a conversation's status map is (0.9.0). */
    private enum class Step { DONE, WAITING, FAILED, OFF }

    /**
     * Where a conversation is (0.9.0, asked for by a user): its audio on the phone, its text,
     * its copy in Drive, each with why it waits or failed, and a button to try again.
     */
    @Composable
    private fun StatusMap(item: Item) {
        val now = System.currentTimeMillis()
        val record = loaded.value[item.day]
        val onPhone = record == null || Export.chunksOf(item.startMs, item.endMs, record.chunks).isNotEmpty()
        val t = tStatus.value
        val idle = t.phase == TranscriptionHost.Phase.IDLE
        val split = splitMinutes.intValue * 60_000L
        val wait = uploadMinutes.intValue * 60_000L

        val (textStep, textSaid) = when {
            item.conversation != null -> Step.DONE to stringResource(R.string.step_text_done)
            !transcribeHere.value -> Step.OFF to stringResource(R.string.step_text_off)
            !idle -> Step.WAITING to stringResource(R.string.step_text_running)
            !modelAvailable.value -> Step.FAILED to stringResource(R.string.step_text_no_model)
            t.failed -> Step.FAILED to stringResource(R.string.step_text_failed)
            !ChargingJob.mayRun(this) -> Step.WAITING to stringResource(R.string.step_text_saver)
            !anyTime.value && getSystemService(android.os.BatteryManager::class.java)?.isCharging != true ->
                Step.WAITING to stringResource(R.string.step_text_charger)
            else -> {
                // The transcriber takes the newest day first and each day from its oldest audio.
                val ahead = pending.value.filterKeys { it > item.day }.values.sum() +
                    (record?.waiting.orEmpty().filter { it.startMs < item.startMs }.sumOf { it.durationMs })
                Step.WAITING to if (ahead >= 60_000L) stringResource(R.string.step_text_queue, duration(ahead))
                else stringResource(R.string.step_text_queue_short)
            }
        }

        val d = drive.value
        val marks = uploads.value
        val base = driveBase(item)
        val due = item.endMs + split + wait
        val rhythm = d.rhythm.minutes * 60_000L
        val (driveStep, driveSaid) = when {
            !d.on -> Step.OFF to stringResource(R.string.step_drive_off)
            marks.uploaded(item.day, "$base.ogg") -> Step.DONE to marks.uploadedAt(item.day, "$base.ogg").let { at ->
                if (at > 0) stringResource(R.string.step_drive_done, clock(at)) else stringResource(R.string.step_drive_done_plain)
            }
            now - item.endMs < split -> Step.WAITING to stringResource(R.string.step_drive_open)
            marks.failed(item.day, "$base.ogg") -> Step.FAILED to driveFailure(marks.failureCode(item.day, "$base.ogg"))
            d.needsSignIn -> Step.FAILED to stringResource(R.string.step_drive_sign_in)
            d.running && now >= due -> Step.WAITING to stringResource(R.string.step_drive_running)
            d.rhythm == DriveCopy.Rhythm.CHARGING -> Step.WAITING to stringResource(R.string.step_drive_charging)
            d.rhythm.minutes > 0 && now < due + rhythm -> Step.WAITING to stringResource(R.string.step_drive_rhythm, d.rhythm.minutes)
            now < due -> Step.WAITING to stringResource(R.string.step_drive_at, clock(due))
            d.wifiOnly -> Step.WAITING to stringResource(R.string.step_drive_queue_wifi)
            else -> Step.WAITING to stringResource(R.string.step_drive_queue)
        }
        val overdue = driveStep == Step.WAITING && now > due + rhythm + 5 * 60_000L && !d.running
        val canRetryUpload = d.on && !d.needsSignIn && (driveStep == Step.FAILED || overdue)
        val canTranscribe = item.conversation == null && transcribeHere.value && modelAvailable.value && idle

        Card {
            Text(stringResource(R.string.status_map_title), style = MaterialTheme.typography.titleSmall, color = Palette.Ink)
            StepLine(
                R.string.step_audio,
                if (onPhone) Step.DONE else Step.OFF,
                if (onPhone) stringResource(R.string.step_audio_saved, duration(item.durationMs)) else stringResource(R.string.step_audio_gone),
            )
            StepLine(R.string.step_text, textStep, textSaid)
            StepLine(R.string.step_drive, driveStep, driveSaid)
            if (canTranscribe || canRetryUpload) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    if (canTranscribe) SmallButton(stringResource(R.string.transcribe_now)) { transcribeNow() }
                    if (canRetryUpload) SmallButton(stringResource(R.string.retry_upload)) { retryUpload(item) }
                }
            }
            if (retried.value == item.key && driveStep != Step.DONE) {
                Text(stringResource(R.string.retry_requested), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            }
        }
    }

    @Composable
    private fun driveFailure(code: Int): String = when (code) {
        0 -> stringResource(R.string.step_drive_failed_net)
        401 -> stringResource(R.string.step_drive_failed_auth)
        403 -> stringResource(R.string.step_drive_failed_403)
        404 -> stringResource(R.string.step_drive_failed_404)
        429, in 500..599 -> stringResource(R.string.step_drive_failed_server)
        else -> stringResource(R.string.step_drive_failed_code, code)
    }

    /** One step: a mark in the step's colour, its name, and what it says; the word carries it, not the hue. */
    @Composable
    private fun StepLine(name: Int, step: Step, said: String) {
        val color = when (step) {
            Step.DONE -> Palette.Ok
            Step.WAITING -> Palette.Pending
            Step.FAILED -> Palette.Failed
            Step.OFF -> Palette.Muted
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.padding(top = 5.dp).size(10.dp).clip(androidx.compose.foundation.shape.CircleShape).background(color))
            Column(Modifier.weight(1f)) {
                Text(stringResource(name), style = MaterialTheme.typography.labelLarge, color = Palette.Ink)
                Text(said, style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            }
        }
    }

    // -- the pendant's connection (0.9.0) ------------------------------------------------

    private fun openLinks() {
        io.execute {
            val records = com.liveratti.digausted.pendant.PendantSettings(this).loadLinks().records
            main.post { linkRecords.value = records }
        }
    }

    @Composable
    private fun gattLabel(code: Int?): String = when (code) {
        null -> stringResource(R.string.gatt_unknown)
        8 -> stringResource(R.string.gatt_8)
        19 -> stringResource(R.string.gatt_19)
        22 -> stringResource(R.string.gatt_22)
        133 -> stringResource(R.string.gatt_133)
        else -> stringResource(R.string.gatt_other, code)
    }

    /**
     * Every disconnection of the week: how long the pendant stayed away and what Android said,
     * and a text file with the same and the holes in the audio, for the user to send.
     */
    @Composable
    private fun LinksScreen(records: List<LinkLedger.Record>) {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val outages = remember(records) { LinkReport.outages(records, now) }
        val summary = remember(outages) { LinkReport.summary(outages, now, zone) }
        val when_ = remember { SimpleDateFormat("EEE d HH:mm", Locale.getDefault()) }
        Column(Modifier.fillMaxSize().background(Palette.Paper).statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { linkRecords.value = null }) {
                    Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back), tint = Palette.Ink, modifier = Modifier.size(24.dp))
                }
                Text(stringResource(R.string.links_title), style = MaterialTheme.typography.titleLarge, color = Palette.Ink)
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Card {
                    Text(stringResource(R.string.links_week, summary.drops), style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
                    if (summary.drops > 0) {
                        val by = summary.byAway
                        for ((away, res) in listOf(
                            LinkReport.Away.UNDER_10S to R.string.links_back_10s,
                            LinkReport.Away.UNDER_1MIN to R.string.links_back_1min,
                            LinkReport.Away.UNDER_10MIN to R.string.links_back_10min,
                            LinkReport.Away.LONGER to R.string.links_back_longer,
                        )) {
                            Text(stringResource(res, by[away] ?: 0), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                        }
                        summary.busiestHour?.let { (h, n) ->
                            Text(stringResource(R.string.links_busiest, String.format(Locale.ROOT, "%02d:00", h), n), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                        }
                    }
                }
                if (summary.byCode.isNotEmpty()) {
                    Card {
                        Text(stringResource(R.string.links_codes), style = MaterialTheme.typography.titleSmall, color = Palette.Ink)
                        for ((code, n) in summary.byCode) {
                            Text(stringResource(R.string.links_code_line, gattLabel(code), n), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                        }
                    }
                }
                Card {
                    Text(stringResource(R.string.links_recent), style = MaterialTheme.typography.titleSmall, color = Palette.Ink)
                    if (outages.isEmpty()) Text(stringResource(R.string.links_none), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                    for (o in outages.asReversed().take(100)) {
                        val at = when_.format(Date(o.downAt))
                        val label = gattLabel(LinkReport.code(o.reason))
                        Text(
                            if (o.upAt != null) stringResource(R.string.links_row, at, duration(o.awayMs(now), seconds = true), label)
                            else stringResource(R.string.links_row_open, at, label),
                            style = MaterialTheme.typography.bodySmall,
                            color = Palette.Meta,
                        )
                    }
                }
            }
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 4.dp)) {
                Text(stringResource(R.string.links_share_body), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                OutlinedButton(onClick = { shareLinks(records) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(48.dp)) {
                    Text(stringResource(R.string.links_share), style = MaterialTheme.typography.labelLarge, color = Palette.Ink)
                }
            }
        }
    }

    /** The diagnosis as a text file the user shares where they like (ADR 0001: only by their hand). */
    private fun shareLinks(records: List<LinkLedger.Record>) {
        io.execute {
            val store = host.store
            val days = synchronized(store) { store.days() }.take(7)
            val rows = days.map { day ->
                val r = Days.read(this, day)
                Triple(
                    day,
                    r.chunks.map { it.startedAtMs to it.durationMs },
                    (r.conversations.map { it.startMs to it.endMs } + r.waiting.map { it.startMs to it.endMs }).sortedBy { it.first },
                )
            }
            val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { null }
            val header = listOf(
                "app ${version ?: "?"}",
                "phone ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.SDK_INT}",
                "split ${splitMinutes.intValue} min, upload wait ${uploadMinutes.intValue} min, transcription ${if (transcribeHere.value) "on" else "off"}",
            )
            val d = DriveCopy.state(this)
            val spent = listOf(
                "drive ${if (d.on) "on" else "off"}, wifi only ${d.wifiOnly}, rhythm ${d.rhythm}, keep ${d.keepDays} days",
                "places ${if (Places.enabled(this)) "every ${Places.everyMinutes(this)} min, ${Places.mode(this)}" else "off"}",
                "bluetooth saver ${host.settings.bluetoothSaver}, offline sync ${host.settings.offlineSync}",
                "what the app did each day:",
            ) + Usage.lines(this).map { "  $it" }
            val text = LinkReport.text(records, rows, System.currentTimeMillis(), ZoneId.systemDefault(), header + spent)
            val f = File(exportDir(), "go-ahead-link-report.txt").apply { writeText(text) }
            main.post { share(listOf(f), "text/plain") }
        }
    }

    @Composable
    private fun SegmentLine(offsetMs: Long, text: String, color: Color, onClick: (() -> Unit)? = null) {
        Row(
            (if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(elapsed(offsetMs), style = MaterialTheme.typography.bodySmall, color = Palette.Meta, modifier = Modifier.width(48.dp).padding(top = 3.dp))
            Text(text, style = MaterialTheme.typography.bodyLarge, color = color, modifier = Modifier.weight(1f))
        }
    }

    // -- Search --------------------------------------------------------------------------

    @Composable
    private fun Search() {
        var query by rememberSaveable { mutableStateOf("") }
        var range by rememberSaveable { mutableIntStateOf(0) }
        Text(stringResource(R.string.tab_search), style = MaterialTheme.typography.headlineLarge)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.search_hint), style = MaterialTheme.typography.bodyLarge) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null, tint = Palette.Ink, modifier = Modifier.size(20.dp)) },
            textStyle = MaterialTheme.typography.bodyLarge,
            shape = RoundedCornerShape(28.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Palette.Card,
                unfocusedContainerColor = Palette.Card,
                unfocusedBorderColor = Palette.Track,
                focusedBorderColor = Palette.AccentLine,
            ),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(R.string.range_week, R.string.range_month, R.string.range_all).forEachIndexed { i, label ->
                Chip(selected = range == i, onClick = { range = i }, label = stringResource(label))
            }
        }
        LaunchedEffect(Unit) { if (searchIndex.value == null) readSearchIndex() }
        val all = searchIndex.value ?: return
        if (all.values.all { it.isEmpty() }) {
            Text(stringResource(R.string.search_empty), style = MaterialTheme.typography.bodyMedium, color = Palette.Meta)
            return
        }
        if (query.isBlank()) return
        val since = when (range) {
            0 -> System.currentTimeMillis() - 7 * DAY_MS
            1 -> System.currentTimeMillis() - 31 * DAY_MS
            else -> 0L
        }
        val hits = all.flatMap { (day, list) -> list.map { day to it } }
            .filter { (_, c) -> c.endMs >= since && Conversations.matches(c.text, query) }
            .sortedByDescending { it.second.startMs }
        if (hits.isEmpty()) {
            Text(stringResource(R.string.search_nothing_found), style = MaterialTheme.typography.bodyMedium, color = Palette.Meta)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((day, c) in hits.take(50)) {
                Text(dayLabel(day), style = MaterialTheme.typography.bodySmall, color = Palette.Meta, modifier = Modifier.padding(top = 4.dp))
                ConversationRow(day, c, highlight = query)
            }
        }
    }

    // -- Pendant -------------------------------------------------------------------------

    @Composable
    private fun Settings() {
        // What is on disk changes while the user is elsewhere in the app.
        LaunchedEffect(Unit) { readDisk() }
        Text(stringResource(R.string.tab_settings), style = MaterialTheme.typography.headlineLarge)
        SectionLabel(stringResource(R.string.tab_pendant))
        Card {
            SwitchRow(stringResource(R.string.use_pendant), enabled.value) { flip(it) }
            Text(stringResource(R.string.omi_app_warning), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            message.value?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Error) }
            HorizontalDivider(color = Palette.Track)
            Text(stringResource(R.string.service_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            if (!keepAwake.value) {
                Text(stringResource(R.string.service_asleep), style = MaterialTheme.typography.bodySmall, color = Palette.Error)
                TextButton(onClick = { askKeepAwake() }, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(R.string.service_allow), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                }
            }
            if (enabled.value) {
                TextButton(onClick = { stopAndClose() }, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(R.string.service_stop), style = MaterialTheme.typography.labelLarge, color = Palette.Error)
                }
            }
        }

        PendantOptions()

        SectionLabel(stringResource(R.string.mute_section))
        Card {
            SwitchRow(stringResource(R.string.hold_to_mute), holdMutes.value) {
                host.settings.holdMutes = it
                holdMutes.value = it
            }
            HorizontalDivider(color = Palette.Track)
            Text(stringResource(R.string.mute_for), style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (minutes in Mute.CAPS) {
                    Chip(
                        selected = cap.value == minutes,
                        onClick = {
                            host.settings.muteCapMinutes = minutes
                            cap.value = minutes
                        },
                        label = if (minutes < 60) stringResource(R.string.duration_minutes, minutes) else stringResource(R.string.cap_hours, minutes / 60),
                    )
                }
            }
        }

        SectionLabel(stringResource(R.string.transcription_section))
        Card {
            SwitchRow(stringResource(R.string.transcribe_here), transcribeHere.value) { flipTranscribeHere(it) }
            Text(
                stringResource(if (transcribeHere.value) R.string.transcribe_here_note else R.string.transcribe_here_off_note),
                style = MaterialTheme.typography.bodySmall,
                color = Palette.Meta,
            )
            if (transcribeHere.value) {
                HorizontalDivider(color = Palette.Track)
                SwitchRow(stringResource(R.string.transcribe_any_time), anyTime.value) {
                    ChargingJob.setAnyTime(this@MainActivity, it)
                    anyTime.value = it
                }
                Text(stringResource(R.string.transcribe_any_time_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            }
        }

        SectionLabel(stringResource(R.string.conversations))
        Card {
            Text(stringResource(R.string.split_label), style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
            MinuteChips(ConversationOptions.SPLIT_MINUTES, splitMinutes.intValue) { m ->
                ConversationOptions.setSplitMinutes(this@MainActivity, m)
                splitMinutes.intValue = m
                // Every day read so far was split by the old gap.
                loaded.value = emptyMap()
                searchIndex.value = null
                readTranscripts()
            }
            HorizontalDivider(color = Palette.Track)
            Text(stringResource(R.string.upload_wait_label), style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
            MinuteChips(ConversationOptions.UPLOAD_MINUTES, uploadMinutes.intValue) { m ->
                ConversationOptions.setUploadMinutes(this@MainActivity, m)
                uploadMinutes.intValue = m
            }
        }

        // Hours with nothing recorded (2026-12-06); the filters moved to Transcripts.
        SectionLabel(stringResource(R.string.pause_section))
        WindowsCard(
            pauseWindows.value,
            note = stringResource(R.string.pause_note),
            newName = stringResource(R.string.pause_default_name),
        ) { changed ->
            pauseWindows.value = changed
            PauseWindows.save(this@MainActivity, changed)
        }

        SectionLabel(stringResource(R.string.places_section))
        Card {
            SwitchRow(stringResource(R.string.places_copy), savePlaces.value) { flipPlaces(it) }
            Text(stringResource(R.string.places_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            if (savePlaces.value) {
                val st = placesStatus.value
                val saved = (st?.lastFixMs ?: 0L) > 0L
                val line = when {
                    st == null -> null
                    !st.granted -> stringResource(R.string.places_denied)
                    saved -> stringResource(
                        R.string.places_last,
                        dayLabel(java.time.LocalDate.ofInstant(java.time.Instant.ofEpochMilli(st.lastFixMs), ZoneId.systemDefault()).toString()),
                        clock(st.lastFixMs),
                        st.fixes,
                    )
                    st.reason == Places.Reason.LOCATION_OFF -> stringResource(R.string.places_location_off)
                    st.reason == Places.Reason.NO_FIX -> stringResource(R.string.places_no_fix)
                    else -> stringResource(R.string.places_none_yet)
                }
                line?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = if (saved) Palette.Meta else Palette.Error)
                }
                TextButton(onClick = { testPlace() }, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(R.string.places_test), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                }
                // How often and how hard the phone is asked (2026-12-13).
                HorizontalDivider(color = Palette.Track)
                Text(stringResource(R.string.places_every_label), style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
                MinuteChips(Places.EVERY_MINUTES, placesEvery.intValue) { m ->
                    Places.setEveryMinutes(this@MainActivity, m)
                    placesEvery.intValue = m
                }
                HorizontalDivider(color = Palette.Track)
                Text(stringResource(R.string.places_mode_label), style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
                Chips {
                    for ((mode, label) in listOf(
                        PlaceRules.Mode.PRECISE to R.string.places_mode_precise,
                        PlaceRules.Mode.SAVER to R.string.places_mode_saver,
                    )) {
                        Chip(
                            selected = placesMode.value == mode,
                            onClick = {
                                Places.setMode(this@MainActivity, mode)
                                placesMode.value = mode
                            },
                            label = stringResource(label),
                        )
                    }
                }
                Text(
                    stringResource(if (placesMode.value == PlaceRules.Mode.PRECISE) R.string.places_mode_precise_note else R.string.places_mode_saver_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.Meta,
                )
            }
            placesMessage.value?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Error) }
        }

        SectionLabel(stringResource(R.string.drive_section))
        DriveCard()

        SectionLabel(stringResource(R.string.storage_section))
        StorageCard(
            onDisk = onDisk.value,
            date = { day -> shortDate(day) },
            onOlderThan = { months -> askPurgeOlderThan(months) },
            onRange = { from, to -> askPurgeBetween(from, to) },
            message = purgeMessage.value,
        )

        SectionLabel(stringResource(R.string.appearance_section))
        Card {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (choice in ThemeChoice.entries) {
                    Chip(
                        selected = theme.value == choice,
                        onClick = {
                            Appearance.setChoice(this@MainActivity, choice)
                            theme.value = choice
                        },
                        label = stringResource(
                            when (choice) {
                                ThemeChoice.SYSTEM -> R.string.theme_system
                                ThemeChoice.LIGHT -> R.string.theme_light
                                ThemeChoice.DARK -> R.string.theme_dark
                            },
                        ),
                    )
                }
            }
        }

        pinned.value?.let { which ->
            Card {
                Text(stringResource(R.string.pendant_label, which), style = MaterialTheme.typography.bodyMedium, color = Palette.Ink)
                if (enabled.value) {
                    Text(stringResource(R.string.drops_this_week, status.value.dropsThisWeek), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                    TextButton(onClick = { openLinks() }, contentPadding = PaddingValues(0.dp)) {
                        Text(stringResource(R.string.drops_detail), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                    }
                }
                TextButton(onClick = { confirmingForget.value = true }, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(R.string.forget_pendant), style = MaterialTheme.typography.labelLarge, color = Palette.Error)
                }
            }
        }
    }

    @Composable
    private fun MinuteChips(choices: List<Int>, chosen: Int, onPick: (Int) -> Unit) {
        Chips {
            for (m in choices) {
                val label = if (m == Places.START_ONLY) stringResource(R.string.places_start_only) else stringResource(R.string.duration_minutes, m)
                Chip(selected = chosen == m, onClick = { onPick(m) }, label = label)
            }
        }
    }

    /** A set of chips that goes on to the next line: in one scrolling row the last was cut off (0.12.0). */
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    @Composable
    private fun Chips(content: @Composable () -> Unit) {
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }

    /** The pendant's light, its buzz and its single tap (asked for on 2026-12-06; ADR 0005). */
    @Composable
    private fun PendantOptions() {
        Card {
            Text(stringResource(R.string.led_label), style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val level = ledLevel.intValue
                for ((value, label) in listOf(LED_OFF to R.string.led_off, LED_LOW to R.string.led_low, LED_NORMAL to R.string.led_normal)) {
                    Chip(
                        selected = level == value || (value == LED_NORMAL && level == com.liveratti.digausted.pendant.PendantSettings.LED_UNTOUCHED),
                        onClick = {
                            host.settings.ledLevel = value
                            ledLevel.intValue = value
                            host.applyLed()
                        },
                        label = stringResource(label),
                    )
                }
            }
            HorizontalDivider(color = Palette.Track)
            SwitchRow(stringResource(R.string.vibrate_pendant), vibratePendant.value) {
                host.settings.vibratePendant = it
                vibratePendant.value = it
            }
            SwitchRow(stringResource(R.string.vibrate_phone), vibratePhone.value) {
                host.settings.vibratePhone = it
                vibratePhone.value = it
            }
            if (vibratePendant.value || vibratePhone.value) {
                Text(stringResource(R.string.vibrate_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            }
            HorizontalDivider(color = Palette.Track)
            SwitchRow(stringResource(R.string.bluetooth_saver), bluetoothSaver.value) {
                host.settings.bluetoothSaver = it
                bluetoothSaver.value = it
                host.applyPriority()
            }
            Text(stringResource(R.string.bluetooth_saver_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            HorizontalDivider(color = Palette.Track)
            // ADR 0006: off unless the user turns it on; it takes effect on the next connection.
            SwitchRow(stringResource(R.string.offline_sync), offlineSync.value) {
                host.settings.offlineSync = it
                offlineSync.value = it
            }
            if (offlineSync.value) {
                Text(stringResource(R.string.offline_sync_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                status.value.offline?.let { v ->
                    val line = when (v.state) {
                        OfflineView.State.RUNNING -> stringResource(R.string.offline_running, v.percent)
                        OfflineView.State.DONE -> stringResource(R.string.offline_done, duration(Math.round(v.seconds * 1000)), clock(v.atMs))
                        OfflineView.State.NOTHING -> stringResource(R.string.offline_nothing, clock(v.atMs))
                        OfflineView.State.INTERRUPTED -> stringResource(R.string.offline_interrupted)
                        OfflineView.State.UNREADABLE -> stringResource(R.string.offline_unreadable)
                        OfflineView.State.FULL -> stringResource(R.string.offline_full)
                    }
                    Text(line, style = MaterialTheme.typography.bodySmall, color = Palette.Ink)
                }
            }
            HorizontalDivider(color = Palette.Track)
            Text(stringResource(R.string.single_tap), style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
            val tap = singleTap.value
            // One option per line (0.8.0): in a single scrolling row the last ones were cut off.
            Column(Modifier.selectableGroup()) {
                for ((choice, label) in listOf(
                    SingleTap.NOTHING to R.string.tap_nothing,
                    SingleTap.END_CONVERSATION to R.string.tap_end,
                    SingleTap.TOGGLE_MUTE to R.string.tap_mute,
                    SingleTap.ASSISTANT to R.string.tap_assistant,
                    SingleTap.OPEN_SELF to R.string.tap_open_self,
                    SingleTap.OPEN_APP to R.string.tap_open_app,
                )) {
                    val text = if (choice == SingleTap.OPEN_APP && tapAppLabel.value != null) {
                        stringResource(R.string.tap_open_app_named, tapAppLabel.value!!)
                    } else {
                        stringResource(label)
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = tap == choice,
                                role = androidx.compose.ui.semantics.Role.RadioButton,
                                onClick = {
                                    if (choice == SingleTap.OPEN_APP && host.settings.tapPackage == null) {
                                        pickingApp.value = true
                                    } else {
                                        host.settings.singleTap = choice
                                        singleTap.value = choice
                                    }
                                    canOverlay.value = android.provider.Settings.canDrawOverlays(this@MainActivity)
                                },
                            )
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(selected = tap == choice, onClick = null)
                        Text(text, style = MaterialTheme.typography.bodyLarge, color = Palette.Ink, modifier = Modifier.padding(start = 12.dp).weight(1f))
                    }
                }
            }
            if (tap == SingleTap.OPEN_APP) {
                TextButton(onClick = { pickingApp.value = true }, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(R.string.tap_pick_app), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                }
            }
            if (tap in OPENS_A_SCREEN && !canOverlay.value) {
                Text(
                    stringResource(if (tap == SingleTap.ASSISTANT) R.string.tap_assistant_needs else R.string.tap_open_needs),
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.Error,
                )
                TextButton(
                    onClick = {
                        runCatching {
                            startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        }
                    },
                    contentPadding = PaddingValues(0.dp),
                ) { Text(stringResource(R.string.tap_assistant_allow), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark) }
            }
        }
    }

    @Composable
    private fun DriveCard() {
        val d = drive.value
        Card {
            SwitchRow(stringResource(R.string.drive_copy), d.on) { flipDrive(it) }
            if (!d.on) {
                Text(stringResource(R.string.drive_copy_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            } else {
                d.account?.let { Text(stringResource(R.string.drive_account, it), style = MaterialTheme.typography.bodyMedium, color = Palette.Ink) }
                val line = when {
                    d.running -> stringResource(R.string.drive_copying)
                    d.needsSignIn -> stringResource(R.string.drive_sign_in_again)
                    d.failed -> stringResource(R.string.drive_failed)
                    d.lastCopyMs > 0 -> stringResource(R.string.drive_last_copy, dayLabel(java.time.LocalDate.ofInstant(java.time.Instant.ofEpochMilli(d.lastCopyMs), ZoneId.systemDefault()).toString()), clock(d.lastCopyMs), d.copied)
                    else -> stringResource(if (d.wifiOnly) R.string.drive_waiting_wifi else R.string.drive_waiting)
                }
                Text(line, style = MaterialTheme.typography.bodySmall, color = if (d.needsSignIn || d.failed) Palette.Error else Palette.Meta)
                HorizontalDivider(color = Palette.Track)
                var folder by remember(d.folder) { mutableStateOf(d.folder) }
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.drive_folder), style = MaterialTheme.typography.bodyMedium) },
                    textStyle = MaterialTheme.typography.bodyLarge,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Palette.Card,
                        unfocusedContainerColor = Palette.Card,
                        unfocusedBorderColor = Palette.Track,
                        focusedBorderColor = Palette.AccentLine,
                    ),
                )
                Text(stringResource(R.string.drive_folder_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                if (DriveCopy.folderName(folder) != d.folder) {
                    TextButton(
                        onClick = { DriveCopy.setFolder(this@MainActivity, folder) },
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Text(stringResource(R.string.drive_folder_save), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                    }
                }
                HorizontalDivider(color = Palette.Track)
                SwitchRow(stringResource(R.string.drive_wifi_only), d.wifiOnly) { DriveCopy.setWifiOnly(this@MainActivity, it) }
                Text(stringResource(R.string.drive_wifi_only_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                HorizontalDivider(color = Palette.Track)
                Text(stringResource(R.string.drive_rhythm), style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
                Chips {
                    for (r in DriveCopy.Rhythm.entries) {
                        Chip(
                            selected = d.rhythm == r,
                            onClick = { DriveCopy.setRhythm(this@MainActivity, r) },
                            label = when (r) {
                                DriveCopy.Rhythm.EACH -> stringResource(R.string.drive_rhythm_each)
                                DriveCopy.Rhythm.CHARGING -> stringResource(R.string.drive_rhythm_charging)
                                else -> stringResource(R.string.drive_rhythm_every, r.minutes)
                            },
                        )
                    }
                }
                HorizontalDivider(color = Palette.Track)
                Text(stringResource(R.string.keep_label), style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
                Chips {
                    for (k in DriveCopy.KEEP_DAYS) {
                        Chip(
                            selected = d.keepDays == k,
                            onClick = { if (k == 0) DriveCopy.setKeepDays(this@MainActivity, 0) else confirmingKeep.value = k },
                            label = if (k == 0) stringResource(R.string.keep_never) else stringResource(R.string.keep_days, k),
                        )
                    }
                }
                Text(stringResource(R.string.keep_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                if (d.freedAtMs > 0) {
                    val day = dayLabel(java.time.LocalDate.ofInstant(java.time.Instant.ofEpochMilli(d.freedAtMs), ZoneId.systemDefault()).toString())
                    Text(stringResource(R.string.keep_freed, day, Purge.size(d.freedBytes)), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (d.needsSignIn) {
                        TextButton(onClick = { flipDrive(true) }, contentPadding = PaddingValues(0.dp)) {
                            Text(stringResource(R.string.drive_authorize), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                        }
                    } else if (!d.running) {
                        TextButton(onClick = { DriveJob.soon(this@MainActivity) }, contentPadding = PaddingValues(0.dp)) {
                            Text(stringResource(R.string.drive_copy_now), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                        }
                    }
                }
            }
            driveMessage.value?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Error) }
        }
    }

    /** The automatic deletion is asked once, with what goes and what stays (ADR 0008). */
    @Composable
    private fun KeepDialog(days: Int) {
        AlertDialog(
            onDismissRequest = { confirmingKeep.value = null },
            containerColor = Palette.Card,
            title = { Text(stringResource(R.string.keep_title, days), style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(
                    stringResource(if (transcribeHere.value) R.string.keep_body else R.string.keep_body_no_text),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmingKeep.value = null
                    DriveCopy.setKeepDays(this, days)
                }) { Text(stringResource(R.string.keep_confirm), color = Palette.Error) }
            },
            dismissButton = { TextButton(onClick = { confirmingKeep.value = null }) { Text(stringResource(R.string.cancel), color = Palette.AccentDark) } },
        )
    }

    @Composable
    private fun ForgetDialog() {
        AlertDialog(
            onDismissRequest = { confirmingForget.value = false },
            containerColor = Palette.Card,
            title = { Text(stringResource(R.string.forget_title), style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(
                    stringResource(R.string.forget_body, stringResource(R.string.app_name), stringResource(R.string.use_pendant)),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = { TextButton(onClick = { forget() }) { Text(stringResource(R.string.forget_confirm), color = Palette.Error) } },
            dismissButton = { TextButton(onClick = { confirmingForget.value = false }) { Text(stringResource(R.string.cancel), color = Palette.AccentDark) } },
        )
    }

    private fun appLabel(pkg: String): String? = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()

    /** The apps the single tap can open: every one with a launcher icon, by name (0.8.0). */
    @Composable
    private fun AppPicker() {
        val apps = remember {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            packageManager.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
                .filter { it.first != packageName }
                .distinctBy { it.first }
                .sortedWith(compareBy(java.text.Collator.getInstance(Locale.getDefault())) { it.second })
        }
        AlertDialog(
            onDismissRequest = { pickingApp.value = false },
            containerColor = Palette.Card,
            title = { Text(stringResource(R.string.tap_pick_app), style = MaterialTheme.typography.titleMedium) },
            text = {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.height(420.dp)) {
                    items(apps.size) { i ->
                        val (pkg, label) = apps[i]
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = Palette.Ink,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    host.settings.tapPackage = pkg
                                    host.settings.singleTap = SingleTap.OPEN_APP
                                    singleTap.value = SingleTap.OPEN_APP
                                    tapAppLabel.value = label
                                    pickingApp.value = false
                                }
                                .padding(vertical = 12.dp),
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { pickingApp.value = false }) { Text(stringResource(R.string.cancel), color = Palette.AccentDark) } },
        )
    }

    // -- parts ---------------------------------------------------------------------------

    // -- formatting ----------------------------------------------------------------------

    /** «sábado 29 de noviembre» / «Saturday, November 29», in the phone's language. */
    private fun longDate(ms: Long): String {
        val locale = Locale.getDefault()
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM")
        return SimpleDateFormat(pattern, locale).format(Date(ms)).replace(",", "").let {
            if (locale.language == "en") it else it.lowercase(locale)
        }
    }

    /**
     * A store day (yyyy-MM-dd) as a short date with its year: «2 dic 2026». For spans, where
     * «From Today to Today» is both wrong and useless.
     */
    private fun shortDate(day: String): String {
        val parsed = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(day) }.getOrNull() ?: return day
        val locale = Locale.getDefault()
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMMy")
        return SimpleDateFormat(pattern, locale).format(parsed).replace(",", "")
    }

    /** A store day (yyyy-MM-dd) as «Today», «Yesterday» or its long date. */
    @Composable
    private fun dayLabel(day: String): String {
        val parsed = remember(day) { runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(day) }.getOrNull() }
            ?: return day
        val key = { c: Calendar -> c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR) }
        val today = Calendar.getInstance()
        val that = Calendar.getInstance().apply { time = parsed }
        val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        return when (key(that)) {
            key(today) -> stringResource(R.string.tab_today)
            key(yesterday) -> stringResource(R.string.yesterday)
            else -> longDate(parsed.time)
        }
    }

    private fun duration(ms: Long, seconds: Boolean = false): String {
        val minutes = ms / 60_000
        return when {
            seconds && minutes == 0L -> getString(R.string.duration_seconds, ms / 1000)
            seconds && minutes < 60 -> getString(R.string.duration_minutes_seconds, minutes, ms / 1000 % 60)
            minutes < 60 -> getString(R.string.duration_minutes, minutes.coerceAtLeast(if (ms > 0) 1 else 0))
            else -> getString(R.string.duration_hours_minutes, minutes / 60, minutes % 60)
        }
    }

    private fun clock(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    /** Time from the start of a conversation: «0:12», «4:31», «1:02:07». */
    private fun elapsed(ms: Long): String {
        val t = ms.coerceAtLeast(0) / 1000
        return if (t >= 3600) String.format(Locale.US, "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60) else String.format(Locale.US, "%d:%02d", t / 60, t % 60)
    }

    /** The conversation's opening words, or the words around [query] when it was searched. */
    private fun snippet(text: String, query: String?): String {
        val at = if (query.isNullOrBlank()) -1 else Conversations.fold(text).indexOf(Conversations.fold(query.trim()))
        if (at <= 40) return text.take(160)
        return "…" + text.substring(at - 40).take(160)
    }

    /** Today's place line: whether places are on, the last fix today, the file's last upload. */
    private data class PlaceNow(val on: Boolean, val last: com.liveratti.digausted.recording.Place?, val uploadedAt: Long)

    private companion object {
        /** The pendant's advertised name when it has not told us its own yet. */
        const val DEFAULT_PENDANT_NAME = "Omi"
        const val DAY_MS = 24 * 3_600_000L
        const val LED_OFF = 0
        const val LED_LOW = 10
        const val LED_NORMAL = 50
        /** The single-tap jobs that bring a screen up, which Android allows only with the overlay permission. */
        val OPENS_A_SCREEN = setOf(SingleTap.ASSISTANT, SingleTap.OPEN_SELF, SingleTap.OPEN_APP)
    }
}
