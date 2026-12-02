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
import androidx.compose.foundation.horizontalScroll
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
import com.liveratti.digausted.pendant.Mute
import com.liveratti.digausted.pendant.Omi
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
import com.liveratti.digausted.recording.Places
import com.liveratti.digausted.recording.Purge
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
    private val conversations = mutableStateOf(mapOf<String, List<Conversation>>())
    private val modelAvailable = mutableStateOf(true)
    private val untranscribed = mutableStateOf(mapOf<String, List<Untranscribed>>())
    private val opened = mutableStateOf<Pair<String, Long>?>(null)
    private val selecting = mutableStateOf(false)
    private val anyTime = mutableStateOf(true)
    /**
     * Selected time ranges (epoch ms), not row keys: audio that gets transcribed while selected
     * becomes a conversation with a slightly different start, and must stay selected.
     */
    private val selected = mutableStateOf(setOf<LongRange>())
    private var lastAudioRead = 0L
    private var lastPhase = TranscriptionHost.Phase.IDLE
    private var lastRead = 0L
    private val onTranscription: (TranscriptionHost.Status) -> Unit = { s ->
        main.post {
            tStatus.value = s
            val now = System.currentTimeMillis()
            if (s.phase != lastPhase || now - lastRead > 5_000) {
                lastPhase = s.phase
                lastRead = now
                readTranscripts()
            }
        }
    }

    /** Which hours of the day the lists show, and the one the user set from the list itself. */
    private val windows = mutableStateOf(listOf<TimeWindow>())
    private val hoursFilter = mutableStateOf<TimeWindow?>(null)
    private val askingWindow = mutableStateOf(false)
    /** One day only, picked in the calendar; null is every day. */
    private val onlyDay = mutableStateOf<String?>(null)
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
                counts()
                readTranscripts()
                readDisk()
            }
        }
    }

    private val savePlaces = mutableStateOf(false)
    private val placesMessage = mutableStateOf<String?>(null)
    private val placesStatus = mutableStateOf<Places.Status?>(null)

    /** Whether this phone transcribes at all, or only keeps and copies the audio (2026-12-02). */
    private val transcribeHere = mutableStateOf(true)

    /** Whether Android lets the recording run without putting the app to sleep. */
    private val keepAwake = mutableStateOf(true)

    private val onDisk = mutableStateOf(Purge.OnDisk(null, null, 0, 0))
    private val confirmingPurge = mutableStateOf<Purge.Taken?>(null)
    private val purgeMessage = mutableStateOf<String?>(null)

    private val drive = mutableStateOf(DriveCopy.State())
    private val driveMessage = mutableStateOf<String?>(null)
    private val onDrive: (DriveCopy.State) -> Unit = { s -> main.post { drive.value = s } }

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
                counts()
                val now = System.currentTimeMillis()
                if (now - lastAudioRead > 10_000) readTranscripts()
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
        readTranscripts()
        readDisk()
        PendantService.sync(this)
    }

    override fun onPause() {
        host.onStatus = null
        transcription.unlisten(onTranscription)
        DriveCopy.unlisten(onDrive)
        Mic.unlisten(onMic)
        super.onPause()
    }

    /** Transcripts and what is still pending, read off the main thread. */
    private fun readTranscripts() {
        lastAudioRead = System.currentTimeMillis()
        io.execute {
            val ends = synchronized(host.store) { host.store.conversationEnds() }
            val byDay = transcription.transcripts.days().associateWith { day ->
                Conversations.of(transcription.transcripts.segments(day), ends)
            }
            val audioDays = synchronized(host.store) { host.store.days().associateWith { host.store.chunks(it) } }
            val notYet = audioDays.mapValues { (day, chunks) ->
                Conversations.untranscribed(chunks.map { it.startedAtMs to it.durationMs }, transcription.transcripts.cursor(day), ends)
            }
            val waiting = transcription.pending().toMap()
            val model = transcription.models.ready() || transcription.models.bundled()
            main.post {
                conversations.value = byDay
                untranscribed.value = notYet
                pending.value = waiting
                modelAvailable.value = model
            }
        }
    }

    private fun transcribeNow() {
        TranscribeService.start(this)
    }

    /** A row of the Today list: a transcribed conversation, or audio not transcribed yet. */
    private data class Item(val day: String, val startMs: Long, val endMs: Long, val conversation: Conversation?) {
        val key get() = day to startMs
        val durationMs get() = endMs - startMs
    }

    /** A day's rows, newest first, whatever the hours filter says. */
    private fun rows(day: String): List<Item> =
        (conversations.value[day].orEmpty().map { Item(day, it.startMs, it.endMs, it) } +
            untranscribed.value[day].orEmpty().map { Item(day, it.startMs, it.endMs, null) })
            .sortedByDescending { it.startMs }

    /** A day's rows the hours filter lets through ([TimeWindow]); all of them when there is none. */
    private fun items(day: String): List<Item> {
        val hours = hoursFilter.value ?: return rows(day)
        val zone = ZoneId.systemDefault()
        return rows(day).filter { hours.overlaps(it.startMs, it.endMs, zone) }
    }

    /** The days listed on Today: the last two weeks, or the one picked in the calendar. */
    private fun shownDays(): List<Pair<String, Long>> {
        val only = onlyDay.value
        if (only != null) return days.value.filter { it.first == only }
        return days.value.take(14)
    }

    // A conversation opens from Today, from Search and from the calendar, so it is found
    // among every row of its day and not only among the ones a filter is letting through.
    private fun item(key: Pair<String, Long>?): Item? =
        key?.let { (day, start) -> rows(day).firstOrNull { it.startMs == start } }

    private fun selectedItems(): List<Item> =
        days.value.flatMap { (day, _) -> rows(day) }.filter { isPicked(it) }.sortedBy { it.startMs }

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
        readTranscripts()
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
            main.post {
                if (taken.days.isEmpty()) purgeMessage.value = getString(R.string.storage_nothing_there)
                else confirmingPurge.value = taken
            }
        }
    }

    private fun purge(taken: Purge.Taken) {
        confirmingPurge.value = null
        // A run holding one of these days would keep writing a transcript for audio that is gone.
        transcription.cancel()
        stopSelecting()
        io.execute {
            val gone = synchronized(host.store) { Purge.delete(taken.days, host.store, transcription.transcripts) }
            val places = Places.of(this).log
            gone.days.forEach { places.deleteDay(it) }
            main.post {
                purgeMessage.value = if (gone.days.size == 1) getString(R.string.storage_deleted_one, Purge.size(gone.bytes))
                else getString(R.string.storage_deleted, gone.days.size, Purge.size(gone.bytes))
                if (onlyDay.value in gone.days) onlyDay.value = null
                counts()
                readTranscripts()
                readDisk()
            }
        }
    }

    private fun read() {
        enabled.value = host.settings.enabled
        holdMutes.value = host.settings.holdMutes
        cap.value = host.settings.muteCapMinutes
        status.value = host.status
        counts()
    }

    private fun counts() {
        val store = host.store
        synchronized(store) {
            days.value = store.days().map { it to store.recordedMs(it) }
            dropped.value = store.dropped
        }
        lowSpace.value = store.lowOnSpace()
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
        SEARCH(R.string.tab_search, R.drawable.ic_search),
        SETTINGS(R.string.tab_settings, R.drawable.ic_settings),
    }

    @Composable
    private fun App() {
        var tab by rememberSaveable { mutableStateOf(Tab.TODAY) }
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
                    onlyDay.value = day
                    calendar.value = false
                },
                onSelect = { day ->
                    val list = items(day)
                    if (list.isNotEmpty()) {
                        selecting.value = true
                        list.filter { !isPicked(it) }.forEach { toggle(it) }
                    }
                    onlyDay.value = day
                    calendar.value = false
                },
            )
            return
        }
        if (selecting.value) BackHandler { stopSelecting() }
        Scaffold(
            containerColor = Palette.Paper,
            bottomBar = {
                if (selecting.value && tab == Tab.TODAY) SelectionBar() else NavigationBar(containerColor = Palette.NavBar) {
                    for (t in Tab.entries) {
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { Icon(painterResource(t.icon), contentDescription = null, modifier = Modifier.size(22.dp)) },
                            label = { Text(stringResource(t.label), style = MaterialTheme.typography.labelMedium) },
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
            when (tab) {
                Tab.TODAY -> Page(padding) { Today() }
                Tab.SEARCH -> Page(padding) { Search() }
                Tab.SETTINGS -> Page(padding) { Settings() }
            }
        }
        if (confirmingForget.value) ForgetDialog()
        confirmingPurge.value?.let { taken ->
            PurgeDialog(taken, { day -> shortDate(day) }, onCancel = { confirmingPurge.value = null }, onDelete = { purge(taken) })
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

    // -- Today ---------------------------------------------------------------------------

    @Composable
    private fun Today() {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.tab_today), style = MaterialTheme.typography.headlineLarge)
                Text(longDate(System.currentTimeMillis()), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            }
            IconButton(onClick = { calendar.value = true }) {
                Icon(
                    painterResource(R.drawable.ic_calendar),
                    contentDescription = stringResource(R.string.calendar),
                    tint = Palette.AccentLine,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        StatusCard(status.value)
        MicCard()
        message.value?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Error) }
        status.value.codecRefusal?.let {
            Text(stringResource(it.message, it.codec, Omi.OPUS_20MS), style = MaterialTheme.typography.bodyMedium, color = Palette.Error)
        }
        if (lowSpace.value) Text(stringResource(R.string.low_space), style = MaterialTheme.typography.bodyMedium, color = Palette.Error)

        TranscriptionCard()

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.conversations))
            Spacer(Modifier.weight(1f))
            if (days.value.isNotEmpty()) {
                TextButton(onClick = { if (selecting.value) stopSelecting() else selecting.value = true }) {
                    Text(stringResource(if (selecting.value) R.string.cancel else R.string.select), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                }
            }
        }
        HoursRow()
        onlyDay.value?.let { day ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.only_day, dayLabel(day)), style = MaterialTheme.typography.bodyMedium, color = Palette.Ink, modifier = Modifier.weight(1f))
                TextButton(onClick = { onlyDay.value = null }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(stringResource(R.string.every_day), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (days.value.isEmpty()) {
                Card { Text(stringResource(R.string.no_audio_yet), style = MaterialTheme.typography.bodyLarge, color = Palette.Meta) }
            }
            for ((day, ms) in shownDays()) {
                val list = items(day)
                // With an hours filter on, the day's amount is what the filter is showing.
                val shown = if (hoursFilter.value == null) ms else list.sumOf { it.durationMs }
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${dayLabel(day)} · ${duration(shown)}", style = MaterialTheme.typography.bodySmall, color = Palette.Meta, modifier = Modifier.weight(1f))
                    if (selecting.value && list.isNotEmpty()) {
                        val all = list.all { isPicked(it) }
                        TextButton(onClick = { list.filter { isPicked(it) == all }.forEach { toggle(it) } }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text(stringResource(if (all) R.string.unselect_day else R.string.select_day), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                        }
                    }
                }
                for (i in list) ItemRow(i)
                if (list.isEmpty()) {
                    Card {
                        Text(
                            stringResource(if (hoursFilter.value != null) R.string.window_nothing else R.string.no_speech_day),
                            style = MaterialTheme.typography.bodyLarge,
                            color = Palette.Meta,
                        )
                    }
                }
            }
        }
        if (dropped.value > 0) {
            Text(stringResource(R.string.dropped_fragments, dropped.value), style = MaterialTheme.typography.bodySmall, color = Palette.Error)
        }
    }

    /** The hours of the day, as chips: «Any time», the user's own, and one set right here. */
    @Composable
    private fun HoursRow() {
        val chosen = hoursFilter.value
        val kept = windows.value
        if (kept.isEmpty() && chosen == null) return
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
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

    /** This phone's microphone: the second way in, for when the pendant is not being worn. */
    @Composable
    private fun MicCard() {
        val m = mic.value
        Card {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(if (m.recording) R.string.mic_recording else R.string.mic_record),
                        style = MaterialTheme.typography.titleMedium,
                        color = Palette.Ink,
                    )
                    if (m.recording) {
                        Text(elapsed(m.heardMs), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                    }
                }
                Spacer(Modifier.width(12.dp))
                if (m.recording) {
                    Button(
                        onClick = { flipMic(false) },
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent),
                        modifier = Modifier.height(40.dp),
                    ) { Text(stringResource(R.string.mic_stop), style = MaterialTheme.typography.labelLarge) }
                } else {
                    OutlinedButton(
                        onClick = { flipMic(true) },
                        border = BorderStroke(1.dp, Palette.AccentLine),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.AccentDark),
                        modifier = Modifier.height(40.dp),
                    ) { Text(stringResource(R.string.action_turn_on), style = MaterialTheme.typography.labelLarge) }
                }
            }
            if (!m.recording) {
                Text(stringResource(R.string.mic_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            }
            micMessage.value?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Error) }
            if (m.failed) Text(stringResource(R.string.mic_failed), style = MaterialTheme.typography.bodySmall, color = Palette.Error)
        }
    }

    /** Green while it listens, white otherwise; one action that always fits the state. */
    @Composable
    private fun StatusCard(s: PendantBridge.Status) {
        val on = enabled.value
        val listening = on && s.mutedUntil == null && s.link == PendantBridge.Link.CONNECTED && s.ready
        val title: String
        val detail: String?
        when {
            !on -> { title = stringResource(R.string.card_off); detail = null }
            s.mutedUntil != null -> {
                title = stringResource(R.string.status_muted)
                detail = stringResource(R.string.muted_until, SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(s.mutedUntil)))
            }
            listening -> {
                title = stringResource(R.string.card_listening)
                detail = s.battery?.let { stringResource(R.string.card_connected_battery, pendantName.value, it) }
                    ?: stringResource(R.string.card_connected, pendantName.value)
            }
            else -> {
                title = stringResource(PendantService.statusText(s))
                detail = when {
                    s.link == PendantBridge.Link.CONNECTED && s.discoveryGaveUp -> stringResource(R.string.pendant_gave_up, stringResource(R.string.use_pendant))
                    s.link == PendantBridge.Link.CONNECTED && s.discoveryAttempts > 1 -> stringResource(R.string.pendant_still_trying, s.discoveryAttempts)
                    else -> s.battery?.let { stringResource(R.string.card_connected_battery, pendantName.value, it) }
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
            when {
                !on -> Button(
                    onClick = { flip(true) },
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent),
                    modifier = Modifier.height(40.dp),
                ) { Text(stringResource(R.string.action_turn_on), style = MaterialTheme.typography.labelLarge) }
                s.mutedUntil != null -> Button(
                    onClick = { host.unmute() },
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent),
                    modifier = Modifier.height(40.dp),
                ) { Text(stringResource(R.string.resume_recording), style = MaterialTheme.typography.labelLarge) }
                else -> OutlinedButton(
                    onClick = { flip(false) },
                    border = androidx.compose.foundation.BorderStroke(1.dp, if (listening) Color.White else Palette.AccentLine),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = if (listening) Color.White else Palette.AccentDark),
                    modifier = Modifier.height(40.dp),
                ) { Text(stringResource(R.string.action_pause), style = MaterialTheme.typography.labelLarge) }
            }
        }
    }

    /** What is pending, what is running, and the one action: «Transcribe now». */
    @Composable
    private fun TranscriptionCard() {
        val t = tStatus.value
        val waiting = pending.value.values.sum()
        val running = t.phase != TranscriptionHost.Phase.IDLE
        if (!transcribeHere.value) {
            // Transcription is off: the audio is kept and copied, and the amount still says so.
            if (waiting > 0) {
                Card {
                    Text(stringResource(R.string.waiting_audio_only, duration(waiting)), style = MaterialTheme.typography.titleMedium, color = Palette.Ink)
                    Text(stringResource(R.string.transcribe_here_off_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                }
            }
            return
        }
        if (!running && waiting == 0L && !t.failed) return
        Card {
            when {
                t.phase == TranscriptionHost.Phase.PREPARING_MODEL -> {
                    Text(stringResource(R.string.preparing_model), style = MaterialTheme.typography.titleMedium, color = Palette.Ink)
                    Progress(if (t.totalMs > 0) t.doneMs.toFloat() / t.totalMs else null)
                }
                running -> {
                    Text(stringResource(R.string.transcribing_title), style = MaterialTheme.typography.titleMedium, color = Palette.Ink)
                    if (t.totalMs > 0) {
                        Text(stringResource(R.string.transcribing_progress, duration(t.doneMs), duration(t.totalMs)), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                    }
                    Progress(if (t.totalMs > 0) t.doneMs.toFloat() / t.totalMs else null)
                }
                !modelAvailable.value -> Text(stringResource(R.string.model_missing), style = MaterialTheme.typography.bodyMedium, color = Palette.Meta)
                else -> {
                    if (t.failed) Text(stringResource(R.string.transcription_failed), style = MaterialTheme.typography.bodyMedium, color = Palette.Error)
                    if (waiting > 0) Text(stringResource(R.string.waiting_amount, duration(waiting)), style = MaterialTheme.typography.titleMedium, color = Palette.Ink)
                }
            }
            if (modelAvailable.value) {
                Text(stringResource(if (anyTime.value) R.string.transcribe_note_any_time else R.string.transcribe_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            }
            if (!running && waiting > 0 && modelAvailable.value) {
                Button(
                    onClick = { transcribeNow() },
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent),
                    modifier = Modifier.height(44.dp),
                ) { Text(stringResource(R.string.transcribe_now), style = MaterialTheme.typography.labelLarge) }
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
        Column(
            Modifier
                .fillMaxWidth()
                .background(if (picked) Palette.AccentSoft else Palette.Card, RoundedCornerShape(14.dp))
                .then(if (picked) Modifier.border(BorderStroke(1.5.dp, Palette.AccentLine), RoundedCornerShape(14.dp)) else Modifier)
                .combinedClickable(
                    onClick = { if (selectable && selecting.value) toggle(item) else opened.value = item.key },
                    onLongClick = if (selectable) ({ selecting.value = true; toggle(item) }) else null,
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(R.string.time_range, clock(item.startMs), clock(item.endMs), duration(item.durationMs)),
                style = MaterialTheme.typography.bodySmall,
                color = Palette.Meta,
            )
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
        val all = conversations.value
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

        SectionLabel(stringResource(R.string.windows_section))
        WindowsCard(windows.value) { changed ->
            windows.value = changed
            TimeWindows.save(this@MainActivity, changed)
            // The chip that was filtering may have just been edited or removed.
            if (hoursFilter.value != null && changed.none { it == hoursFilter.value }) hoursFilter.value = null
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
                }
                TextButton(onClick = { confirmingForget.value = true }, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(R.string.forget_pendant), style = MaterialTheme.typography.labelLarge, color = Palette.Error)
                }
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

    private companion object {
        /** The pendant's advertised name when it has not told us its own yet. */
        const val DEFAULT_PENDANT_NAME = "Omi"
        const val DAY_MS = 24 * 3_600_000L
    }
}
