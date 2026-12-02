package com.liveratti.digausted.recording

import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One fix: where the phone was at [atMs], and how wide the circle around it is. */
data class Place(val atMs: Long, val latitude: Double, val longitude: Double, val metres: Float) {
    /** `20.588100, -100.388900` — six decimals is about ten centimetres, more than any phone knows. */
    fun coordinates(): String = String.format(java.util.Locale.US, "%.6f, %.6f", latitude, longitude)

    /** The standard Google Maps link for a coordinate, which is what the user asked to be given. */
    fun mapsLink(): String = String.format(java.util.Locale.US, "https://www.google.com/maps/search/?api=1&query=%.6f,%.6f", latitude, longitude)
}

/**
 * Where the recording was, kept beside the audio and never sent anywhere (ADR 0001). One line
 * per fix under `<root>/<yyyy-MM-dd>.jsonl`, `{"t":epochMs,"la":lat,"lo":lon,"m":metres}`.
 *
 * It is a log of fixes, not of conversations: conversations are read from the segments (ADR
 * 0004), so the export asks for the fix nearest the moment a conversation starts.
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

    /** True when any day has a fix at all, so the export knows whether to write the file. */
    fun any(): Boolean = (root.listFiles { f -> f.name.endsWith(".jsonl") } ?: emptyArray()).any { it.length() > 0 }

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

    private companion object {
        const val TAG = "digausted.places"
        const val NEAR_MS = 10 * 60_000L
    }
}

/**
 * Asks the phone where it is while it records, when the user turned that on (off by default,
 * 2026-12-02). A fix is taken when audio starts again after a silence long enough to end a
 * conversation, and at most every [EVERY_MS] otherwise, so a day of recording costs a handful
 * of fixes rather than a continuous track.
 *
 * ⚠️ Nothing here reaches the network: [LocationManager] answers from the phone itself, and the
 * fixes live next to the audio (ADR 0001).
 */
class Places private constructor(context: Context) {
    private val app = context.applicationContext
    val log = PlaceLog(File(app.noBackupFilesDir, "places"))

    @Volatile private var lastSampleMs = 0L
    @Volatile private var lastAudioEndMs = 0L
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
        val resumed = lastAudioEndMs == 0L || startedAtMs - lastAudioEndMs >= RESUME_MS
        lastAudioEndMs = endedAtMs
        val now = System.currentTimeMillis()
        if (resumed || now - lastSampleMs >= EVERY_MS) sample(now)
    }

    /** One fix, asked of the phone and written when it answers. Never blocks the caller. */
    fun sample(now: Long = System.currentTimeMillis()) {
        if (!enabled() || asking || !granted(app)) return
        val manager = app.getSystemService(LocationManager::class.java) ?: return
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) } ?: return
        lastSampleMs = now
        asking = true
        try {
            manager.getCurrentLocation(provider, CancellationSignal(), app.mainExecutor) { location: Location? ->
                asking = false
                if (location != null) log.add(Place(location.time.takeIf { it > 0 } ?: now, location.latitude, location.longitude, location.accuracy))
            }
        } catch (e: SecurityException) {
            asking = false
            Log.w(TAG, "no permission to ask where the phone is", e)
        } catch (e: Exception) {
            asking = false
            Log.w(TAG, "the phone did not say where it is", e)
        }
    }

    companion object {
        private const val TAG = "digausted.places"
        private const val PREFS = "places"
        private const val KEY = "on"

        /** A fix at most this often while audio keeps coming. */
        const val EVERY_MS = 10 * 60_000L

        /** Audio that starts this long after the last ended is a new conversation: worth a fix. */
        const val RESUME_MS = 3 * 60_000L

        val PERMISSIONS = listOf(
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
            android.Manifest.permission.ACCESS_FINE_LOCATION,
        )

        fun enabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false) && granted(context)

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
