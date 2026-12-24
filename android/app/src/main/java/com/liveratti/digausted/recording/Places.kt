package com.liveratti.digausted.recording

import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.os.CancellationSignal
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One fix: where the phone was at [atMs], and how wide the circle around it is. */
data class Place(val atMs: Long, val latitude: Double, val longitude: Double, val metres: Float) {
    /** `20.588100, -100.388900` — six decimals is about ten centimetres, more than any phone knows. */
    fun coordinates(): String = String.format(java.util.Locale.US, "%.6f, %.6f", latitude, longitude)

    /** The standard Google Maps link for a coordinate, which is what the user asked to be given. */
    fun mapsLink(): String = String.format(java.util.Locale.US, "https://www.google.com/maps/search/?api=1&query=%.6f,%.6f", latitude, longitude)
}

/**
 * Where the recording was, kept beside the audio and never sent anywhere except by the copy the
 * user turned on (ADR 0001). One line per fix under `<root>/<yyyy-MM-dd>.jsonl`,
 * `{"t":epochMs,"la":lat,"lo":lon,"m":metres}`.
 *
 * It is a log of fixes, not of conversations: conversations are read from the segments (ADR
 * 0004), so the export asks for the fix nearest the moment a conversation starts, while the
 * day's own file ([csv]) is the whole list, which is the shape the user asked for.
 */
class PlaceLog(private val root: File, private val zone: () -> ZoneId = { ZoneId.systemDefault() }) {
    fun add(place: Place) {
        try {
            // The same fix twice is the same place: a phone that has not moved reports the
            // moment it was measured, not the moment it was asked, so two samples minutes
            // apart can carry one timestamp.
            if (places(dayOf(place.atMs)).lastOrNull()?.atMs == place.atMs) return
            root.mkdirs()
            val line = JSONObject().put("t", place.atMs).put("la", place.latitude)
                .put("lo", place.longitude).put("m", place.metres.toDouble()).toString() + "\n"
            FileOutputStream(File(root, "${dayOf(place.atMs)}.jsonl"), true).use { out ->
                out.write(line.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
        } catch (e: Exception) {
            Log.w(TAG, "a place was not written", e)
        }
    }

    fun places(day: String): List<Place> {
        val file = File(root, "$day.jsonl")
        if (!file.exists()) return emptyList()
        return file.readLines(Charsets.UTF_8).mapNotNull { line ->
            try {
                val o = JSONObject(line)
                Place(o.getLong("t"), o.getDouble("la"), o.getDouble("lo"), o.getDouble("m").toFloat())
            } catch (_: Exception) {
                null
            }
        }.sortedBy { it.atMs }
    }

    /** Every day that has at least one fix. */
    fun days(): List<String> =
        (root.listFiles { f -> f.name.endsWith(".jsonl") } ?: emptyArray())
            .filter { it.length() > 0 }
            .map { it.name.removeSuffix(".jsonl") }
            .sorted()

    /** True when any day has a fix at all, so the export knows whether to write the file. */
    fun any(): Boolean = days().isNotEmpty()

    /**
     * The day's fixes as the user asked for them: `hora,lat,lon`, one line per fix, so the file
     * can be handed to an assistant beside the audio without the text. Null when that day has
     * no fix.
     */
    fun csv(day: String): String? = csvOf(places(day))

    /**
     * The same file for a piece of a day: every fix from [fromMs] to [toMs], widened by
     * [NEAR_MS] at each end, which is the window the export already treats as «this place».
     */
    fun csvBetween(fromMs: Long, toMs: Long): String? {
        val from = fromMs - NEAR_MS
        val to = toMs + NEAR_MS
        val days = (0..1).map { LocalDate.ofInstant(Instant.ofEpochMilli(from), zone()).plusDays(it.toLong()).toString() }
            .plus(LocalDate.ofInstant(Instant.ofEpochMilli(to), zone()).toString())
            .distinct()
        return csvOf(days.flatMap { places(it) }.filter { it.atMs in from..to }.sortedBy { it.atMs })
    }

    private fun csvOf(places: List<Place>): String? {
        if (places.isEmpty()) return null
        val clock = DateTimeFormatter.ofPattern("HH:mm").withZone(zone())
        return buildString {
            append(CSV_HEADER).append('\n')
            places.forEach { p ->
                append(clock.format(Instant.ofEpochMilli(p.atMs)))
                append(String.format(java.util.Locale.US, ",%.6f,%.6f", p.latitude, p.longitude))
                append('\n')
            }
        }
    }

    /** The newest fix of any day, for the line Settings shows. */
    fun lastFixMs(): Long = days().lastOrNull()?.let { places(it).lastOrNull()?.atMs } ?: 0L

    /**
     * The fix nearest [atMs], from that day or the one before, as long as it is no further than
     * [withinMs] away. A fix taken a minute after a conversation starts is still where it started.
     */
    fun nearest(atMs: Long, withinMs: Long = NEAR_MS): Place? {
        val day = LocalDate.ofInstant(Instant.ofEpochMilli(atMs), zone())
        return (places(day.minusDays(1).toString()) + places(day.toString()))
            .minByOrNull { kotlin.math.abs(it.atMs - atMs) }
            ?.takeIf { kotlin.math.abs(it.atMs - atMs) <= withinMs }
    }

    fun deleteDay(day: String) {
        File(root, "$day.jsonl").delete()
    }

    private fun dayOf(epochMs: Long): String = LocalDate.ofInstant(Instant.ofEpochMilli(epochMs), zone()).toString()

    companion object {
        /** The header the user asked for, literal: the file is read by his assistant, not by us. */
        const val CSV_HEADER = "hora,lat,lon"
        private const val TAG = "digausted.places"
        const val NEAR_MS = 10 * 60_000L
    }
}

/**
 * When a fix is due and how it is asked for, kept apart from Android so it can be tested
 * (2026-12-13, a user asked whether the place is taken by time or per transcription, to choose
 * how often, and for a battery-saving mode).
 *
 * It is neither a timer nor tied to transcription: a fix is due when audio lands that opens a
 * conversation (the audio before it ended at least the user's split ago) or when the last try is
 * at least the user's interval old. No audio, no fix: the place belongs to the recording.
 */
object PlaceRules {
    /** How the phone is asked. */
    enum class Mode { PRECISE, SAVER }

    fun resumed(lastAudioEndMs: Long, startedAtMs: Long, splitMs: Long): Boolean =
        lastAudioEndMs == 0L || startedAtMs - lastAudioEndMs >= splitMs

    /**
     * [everyMs] is [START_ONLY_MS] when the user wants one point per conversation and no more.
     * [retryAtMs] is when a try that gave nothing may be repeated, 0 when none is owed.
     */
    fun due(resumed: Boolean, nowMs: Long, lastSampleMs: Long, everyMs: Long, retryAtMs: Long = 0L): Boolean =
        resumed || nowMs - lastSampleMs >= everyMs || (retryAtMs > 0L && nowMs >= retryAtMs)

    /** Whether speech at [startMs] opens a conversation, the one before it having ended at [lastEndMs]. */
    fun opens(lastEndMs: Long, startMs: Long, splitMs: Long, ends: List<Long>): Boolean =
        startMs > lastEndMs && (startMs - lastEndMs >= splitMs || ends.any { it in lastEndMs..startMs })

    /** The interval that never comes round. */
    const val START_ONLY_MS = Long.MAX_VALUE

    /**
     * How long to wait after [failures] tries in a row gave nothing: 1, 2, 4… minutes, never
     * longer than the interval nor than [MAX_RETRY_MS]. A phone that cannot be located (indoors,
     * no Wi-Fi) used to be asked every minute for as long as it stayed there (0.12.0).
     */
    fun retryMs(failures: Int, everyMs: Long): Long =
        minOf(Places.RETRY_MS shl (failures - 1).coerceIn(0, 10), maxOf(everyMs, Places.RETRY_MS), MAX_RETRY_MS)

    private const val MAX_RETRY_MS = 30 * 60_000L

    /**
     * How old a fix the phone already holds may be and still count as the place. Precise mode only
     * uses one when a fresh fix never came ([Places.LAST_KNOWN_MS]); saver mode uses it first,
     * without asking, while it is no older than the interval, so it is never staler than the
     * interval promises.
     */
    fun lastKnownWindowMs(mode: Mode, everyMs: Long): Long = when (mode) {
        Mode.PRECISE -> Places.LAST_KNOWN_MS
        Mode.SAVER -> minOf(everyMs, Places.LAST_KNOWN_MS)
    }

    /** The provider asked, in order of preference: saver never wakes the GPS while another exists. */
    fun providers(mode: Mode): List<String> = when (mode) {
        Mode.PRECISE -> listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        Mode.SAVER -> listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
    }

    /** What the fused provider is asked for: GPS-grade, or Wi-Fi and cell only. */
    fun quality(mode: Mode): Int = when (mode) {
        Mode.PRECISE -> LocationRequest.QUALITY_HIGH_ACCURACY
        Mode.SAVER -> LocationRequest.QUALITY_LOW_POWER
    }
}

/**
 * Asks the phone where it is while it records, when the user turned that on (off by default,
 * 2026-12-02). A fix is taken when audio starts again after a silence long enough to end a
 * conversation — which is when a new audio file begins — and at most every interval the user
 * chose otherwise ([everyMinutes], 10 min by default), so a day of recording costs a handful of
 * fixes rather than a continuous track. The rules are [PlaceRules].
 *
 * ⚠️ Nothing here reaches the network: [LocationManager] answers from the phone itself, and the
 * fixes live next to the audio (ADR 0001).
 *
 * ⚠️ A switch that is on and writes nothing is a defect, not a quiet state (2026-12-02): every
 * try is remembered ([status]) so the screen can say when the last fix was and why there is
 * none, and a try that fails is retried sooner than the interval ([PlaceRules.retryMs]).
 *
 * Nothing stays subscribed: each fix is one `getCurrentLocation`, which Android ends by itself
 * when it answers, and which is cancelled here after [WAIT_MS] when it does not.
 */
class Places private constructor(context: Context) {
    private val app = context.applicationContext
    val log = PlaceLog(File(app.noBackupFilesDir, "places"))

    @Volatile private var lastSampleMs = 0L
    @Volatile private var lastAudioEndMs = 0L
    @Volatile private var lastSpeechEndMs = 0L
    @Volatile private var retryAtMs = 0L
    @Volatile private var failures = 0
    @Volatile private var asking = false

    fun enabled(): Boolean = enabled(app)

    /**
     * Called as each chunk of audio lands. Takes a fix when this chunk opens a conversation
     * (the audio before it ended more than [com.liveratti.digausted.transcription.Conversations.SILENCE_SPLIT_MS]
     * ago) or when the last fix is old.
     */
    fun onChunk(startedAtMs: Long, endedAtMs: Long) {
        if (!enabled()) {
            lastAudioEndMs = endedAtMs
            return
        }
        val split = com.liveratti.digausted.transcription.ConversationOptions.splitMs(app)
        val resumed = PlaceRules.resumed(lastAudioEndMs, startedAtMs, split)
        lastAudioEndMs = endedAtMs
        val now = System.currentTimeMillis()
        if (PlaceRules.due(resumed, now, lastSampleMs, everyMs(app), retryAtMs)) sample(now)
    }

    /**
     * What the speech gate has just heard, for «only when it starts»: the pendant streams through
     * silence, so the audio alone shows no start and the whole day would get one point. A
     * conversation starts when someone talks after the user's split of silence, or after the
     * double tap that ended the one before ([ends]).
     */
    fun onSpeech(stretches: List<Pair<Long, Long>>, ends: List<Long>) {
        val split = com.liveratti.digausted.transcription.ConversationOptions.splitMs(app)
        val now = System.currentTimeMillis()
        var started = 0L
        for ((a, b) in stretches.sortedBy { it.first }) {
            if (PlaceRules.opens(lastSpeechEndMs, a, split, ends)) started = a
            lastSpeechEndMs = maxOf(lastSpeechEndMs, b)
        }
        if (!startOnly(app) || started == 0L || now - started > FRESH_START_MS) return
        // The audio itself had just started, and its point is already taken.
        if (lastSampleMs >= started - split) return
        sample(now)
    }

    /**
     * One fix, asked of the phone and written when it answers. Never blocks the caller. [force]
     * is the user asking from Settings: it ignores how recently one was taken.
     */
    fun sample(now: Long = System.currentTimeMillis(), force: Boolean = false, then: ((Reason) -> Unit)? = null) {
        if (!force && (asking || !enabled())) return
        if (!granted(app)) {
            remember(Reason.NO_PERMISSION, now)
            then?.invoke(Reason.NO_PERMISSION)
            return
        }
        val manager = app.getSystemService(LocationManager::class.java)
        val mode = mode(app)
        val provider = manager?.let {
            PlaceRules.providers(mode).firstOrNull { p -> runCatching { it.isProviderEnabled(p) }.getOrDefault(false) }
        }
        if (manager == null || provider == null) {
            remember(Reason.LOCATION_OFF, now)
            retrySoon(now)
            then?.invoke(Reason.LOCATION_OFF)
            return
        }
        lastSampleMs = now
        retryAtMs = 0L
        // Saver mode: what the phone already holds, if it is no older than the interval, is the
        // place, and nothing is woken to measure it again.
        if (mode == PlaceRules.Mode.SAVER) {
            lastKnown(manager, PlaceRules.lastKnownWindowMs(mode, everyMs(app)))?.let { fix ->
                remember(null, now)
                settle(fix, manager, now, then)
                return
            }
        }
        asking = true
        Usage.add(app, Usage.PLACE_ASKS)
        remember(null, now)
        try {
            // ⚠️ A provider can simply never answer (it does on an emulator, and indoors on a
            // phone). Without a deadline of our own the switch stays on and writes nothing,
            // which is the defect this file exists to avoid: the signal is cancelled after
            // [WAIT_MS] and what the phone already knows is used instead.
            val signal = CancellationSignal()
            val done = java.util.concurrent.atomic.AtomicBoolean(false)
            val request = LocationRequest.Builder(0L)
                .setQuality(PlaceRules.quality(mode))
                .setDurationMillis(WAIT_MS)
                .build()
            manager.getCurrentLocation(provider, request, signal, app.mainExecutor) { location: Location? ->
                if (done.compareAndSet(false, true)) settle(location, manager, now, then)
            }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (done.compareAndSet(false, true)) {
                    runCatching { signal.cancel() }
                    settle(null, manager, now, then)
                }
            }, WAIT_MS)
        } catch (e: SecurityException) {
            asking = false
            remember(Reason.NO_PERMISSION, now)
            then?.invoke(Reason.NO_PERMISSION)
            Log.w(TAG, "no permission to ask where the phone is", e)
        } catch (e: Exception) {
            asking = false
            remember(Reason.NO_FIX, now)
            retrySoon(now)
            then?.invoke(Reason.NO_FIX)
            Log.w(TAG, "the phone did not say where it is", e)
        }
    }

    /**
     * The answer, whatever it was: a fresh fix, or what the phone already knew, or the reason
     * there is neither. A phone indoors can answer nothing at all, and a known place beats an
     * empty file.
     */
    private fun settle(location: Location?, manager: LocationManager, now: Long, then: ((Reason) -> Unit)?) {
        asking = false
        val fix = location ?: lastKnown(manager)
        if (fix != null) {
            failures = 0
            log.add(Place(fix.time.takeIf { it > 0 } ?: now, fix.latitude, fix.longitude, fix.accuracy))
            remember(Reason.OK, now)
            then?.invoke(Reason.OK)
        } else {
            remember(Reason.NO_FIX, now)
            retrySoon(now)
            then?.invoke(Reason.NO_FIX)
        }
    }

    private fun lastKnown(manager: LocationManager, withinMs: Long = LAST_KNOWN_MS): Location? = try {
        listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time <= withinMs }
            .maxByOrNull { it.time }
    } catch (e: SecurityException) {
        null
    }

    /** A try that gave nothing is tried again before the interval, each time waiting longer. */
    private fun retrySoon(now: Long) {
        failures += 1
        lastSampleMs = now
        retryAtMs = now + PlaceRules.retryMs(failures, everyMs(app))
    }

    private fun remember(reason: Reason?, now: Long) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            putLong(KEY_LAST_TRY, now)
            if (reason != null) putString(KEY_REASON, reason.name)
        }.apply()
    }

    /** Why the last try wrote a fix or did not. */
    enum class Reason { OK, NO_PERMISSION, LOCATION_OFF, NO_FIX }

    /** What Settings shows about this switch, so «on» is never silent. */
    data class Status(
        val on: Boolean,
        val granted: Boolean,
        val lastFixMs: Long,
        val fixes: Int,
        val lastTryMs: Long,
        val reason: Reason?,
    )

    fun status(): Status {
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val days = log.days()
        return Status(
            on = p.getBoolean(KEY, false),
            granted = granted(app),
            lastFixMs = log.lastFixMs(),
            fixes = days.sumOf { log.places(it).size },
            lastTryMs = p.getLong(KEY_LAST_TRY, 0),
            reason = p.getString(KEY_REASON, null)?.let { name -> runCatching { Reason.valueOf(name) }.getOrNull() },
        )
    }

    companion object {
        private const val TAG = "digausted.places"
        private const val PREFS = "places"
        private const val KEY = "on"
        private const val KEY_LAST_TRY = "last_try"
        private const val KEY_REASON = "last_reason"

        private const val KEY_EVERY = "every_minutes"
        private const val KEY_MODE = "mode"

        /** One point when a conversation starts and none after it (0.12.0). */
        const val START_ONLY = 0

        /** The intervals the user can pick: a fix at most this often while audio keeps coming. */
        val EVERY_MINUTES = listOf(1, 2, 5, 10, 15, 30, 60, START_ONLY)
        const val DEFAULT_EVERY_MINUTES = 10
        val DEFAULT_MODE = PlaceRules.Mode.PRECISE

        fun everyMinutes(context: Context): Int =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_EVERY, DEFAULT_EVERY_MINUTES)
                .takeIf { it in EVERY_MINUTES } ?: DEFAULT_EVERY_MINUTES

        fun setEveryMinutes(context: Context, minutes: Int) {
            if (minutes in EVERY_MINUTES) context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_EVERY, minutes).apply()
        }

        fun startOnly(context: Context): Boolean = enabled(context) && everyMinutes(context) == START_ONLY

        /** A start heard later than this is history (the gate catching up), not where the phone is now. */
        private const val FRESH_START_MS = 10 * 60_000L

        fun everyMs(context: Context): Long =
            everyMinutes(context).let { if (it == START_ONLY) PlaceRules.START_ONLY_MS else it * 60_000L }

        fun mode(context: Context): PlaceRules.Mode =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MODE, null)
                ?.let { name -> runCatching { PlaceRules.Mode.valueOf(name) }.getOrNull() } ?: DEFAULT_MODE

        fun setMode(context: Context, mode: PlaceRules.Mode) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_MODE, mode.name).apply()
        }

        /** After a try that gave nothing, the next chunk of audio may try again this soon. */
        const val RETRY_MS = 60_000L

        /** What the phone already knew counts as the place while it is this fresh. */
        const val LAST_KNOWN_MS = 15 * 60_000L

        /** How long a fix is waited for before what the phone already knows is used. */
        const val WAIT_MS = 20_000L

        val PERMISSIONS = listOf(
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
            android.Manifest.permission.ACCESS_FINE_LOCATION,
        )

        fun enabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false) && granted(context)

        /** The switch as the user left it, even if the permission was taken away afterwards. */
        fun asked(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

        fun setEnabled(context: Context, on: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        }

        fun granted(context: Context): Boolean =
            context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        @Volatile private var instance: Places? = null

        fun of(context: Context): Places = instance ?: synchronized(this) {
            instance ?: Places(context).also { instance = it }
        }
    }
}
