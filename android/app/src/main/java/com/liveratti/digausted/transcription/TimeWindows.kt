package com.liveratti.digausted.transcription

import android.content.Context
import com.liveratti.digausted.R
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * A named stretch of the clock that means the same on every day: «Work» 8:00–17:00, «Personal»
 * 17:00–22:00. The user asked for the hours of the day to be a filter over the whole record
 * rather than something re-entered per day (2026-12-01), so a window is minutes of the day and
 * not two instants.
 *
 * A window whose end is not after its start crosses midnight (22:00–02:00): it is then two
 * stretches of each local day, and both are tried.
 */
data class TimeWindow(val name: String, val fromMinute: Int, val toMinute: Int) {
    val wraps: Boolean get() = toMinute <= fromMinute

    /** Whether `[startMs, endMs)` shares any moment with this window, on any day it touches. */
    fun overlaps(startMs: Long, endMs: Long, zone: ZoneId): Boolean {
        if (endMs <= startMs) return covers(startMs, zone)
        var day = LocalDate.ofInstant(Instant.ofEpochMilli(startMs), zone).minusDays(1)
        val last = LocalDate.ofInstant(Instant.ofEpochMilli(endMs), zone)
        while (!day.isAfter(last)) {
            for ((a, b) in stretches(day, zone)) if (a < endMs && b > startMs) return true
            day = day.plusDays(1)
        }
        return false
    }

    /** Whether one instant falls in this window. */
    fun covers(atMs: Long, zone: ZoneId): Boolean {
        val day = LocalDate.ofInstant(Instant.ofEpochMilli(atMs), zone)
        for (d in listOf(day.minusDays(1), day)) {
            for ((a, b) in stretches(d, zone)) if (atMs >= a && atMs < b) return true
        }
        return false
    }

    /** This window on one local day, in epoch ms; two stretches when it crosses midnight. */
    private fun stretches(day: LocalDate, zone: ZoneId): List<Pair<Long, Long>> {
        val start = at(day, fromMinute, zone)
        val end = at(day, toMinute, zone)
        return if (wraps) listOf(start to at(day.plusDays(1), toMinute, zone)) else listOf(start to end)
    }

    private fun at(day: LocalDate, minute: Int, zone: ZoneId): Long =
        day.atTime(LocalTime.of((minute / 60) % 24, minute % 60)).atZone(zone).toInstant().toEpochMilli()

    fun label(): String = "%02d:%02d – %02d:%02d".format(fromMinute / 60, fromMinute % 60, toMinute / 60, toMinute % 60)

    fun json(): JSONObject = JSONObject().put("n", name).put("f", fromMinute).put("t", toMinute)

    companion object {
        const val MAX = 4

        fun of(o: JSONObject): TimeWindow? {
            val name = o.optString("n").takeIf { it.isNotBlank() } ?: return null
            val from = o.optInt("f", -1)
            val to = o.optInt("t", -1)
            if (from !in 0..1439 || to !in 0..1439) return null
            return TimeWindow(name.take(24), from, to)
        }
    }
}

/** The windows the user keeps in Settings. Two are there from the start, both editable. */
object TimeWindows {
    private const val PREFS = "time_windows"
    private const val KEY = "windows"

    fun defaults(context: Context): List<TimeWindow> = listOf(
        TimeWindow(context.getString(R.string.window_work), 8 * 60, 17 * 60),
        TimeWindow(context.getString(R.string.window_personal), 17 * 60, 22 * 60),
    )

    fun windows(context: Context): List<TimeWindow> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return defaults(context)
        return parse(raw)
    }

    fun parse(raw: String): List<TimeWindow> = try {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { TimeWindow.of(array.getJSONObject(it)) }.take(TimeWindow.MAX)
    } catch (_: Exception) {
        emptyList()
    }

    fun save(context: Context, windows: List<TimeWindow>) {
        val array = JSONArray().apply { windows.take(TimeWindow.MAX).forEach { put(it.json()) } }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, array.toString()).apply()
    }
}

/**
 * The hours in which nothing is recorded (2026-12-06): the pendant stops streaming and the
 * phone's microphone files nothing while one of these covers the clock, and both come back
 * on their own when it ends. None until the user adds one.
 */
object PauseWindows {
    private const val PREFS = "pause_windows"
    private const val KEY = "windows"

    fun windows(context: Context): List<TimeWindow> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        return TimeWindows.parse(raw)
    }

    fun save(context: Context, windows: List<TimeWindow>) {
        val array = JSONArray().apply { windows.take(TimeWindow.MAX).forEach { put(it.json()) } }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, array.toString()).apply()
    }

    /** The window that covers [atMs], if any. */
    fun active(windows: List<TimeWindow>, atMs: Long, zone: ZoneId = ZoneId.systemDefault()): TimeWindow? =
        windows.firstOrNull { it.covers(atMs, zone) }

    /** When the pause in force at [atMs] ends: the first minute none of [windows] covers. */
    fun endOf(windows: List<TimeWindow>, atMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (active(windows, atMs, zone) == null) return null
        var t = atMs - atMs % 60_000L
        val limit = atMs + 48 * 3_600_000L
        while (t < limit) {
            t += 60_000L
            if (active(windows, t, zone) == null) return t
        }
        return null
    }
}
