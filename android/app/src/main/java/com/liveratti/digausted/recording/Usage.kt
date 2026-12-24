package com.liveratti.digausted.recording

import android.content.Context
import java.time.LocalDate

/**
 * What the app spent, counted per day and kept a week (0.12.0): processor time, chunks the speech
 * gate heard, Drive runs and uploads, places asked for, connections. A user saw «30.9 %» in the
 * phone's battery screen and nothing in the app could say on what. Only numbers: they stay on
 * the phone and go out only in the diagnosis file the user shares.
 *
 * Counted in memory and written at most every [FLUSH_MS], so counting costs nothing itself.
 */
object Usage {
    const val CPU_MS = "cpu_ms"
    const val GATE_MS = "gate_cpu_ms"
    const val GATE_CHUNKS = "gate_chunks"
    const val DRIVE_RUNS = "drive_runs"
    const val DRIVE_ONLINE = "drive_runs_online"
    const val UPLOADS = "uploads"
    const val UPLOAD_KB = "upload_kb"
    const val PLACE_ASKS = "place_asks"
    const val CONNECTS = "connects"
    const val SCANS = "scans"

    private const val PREFS = "usage"
    private const val FLUSH_MS = 10 * 60_000L
    private const val KEEP_DAYS = 7L

    private val held = HashMap<String, Long>()
    private var flushedAt = 0L
    private var cpuSeen = 0L

    @Synchronized
    fun add(context: Context, name: String, n: Long = 1, now: Long = System.currentTimeMillis()) {
        val key = "${LocalDate.now()} $name"
        held[key] = (held[key] ?: 0L) + n
        if (now - flushedAt >= FLUSH_MS || now < flushedAt) flush(context, now)
    }

    /** The processor time this process used since the last call, on the day's count. */
    @Synchronized
    fun cpu(context: Context) {
        val total = android.os.Process.getElapsedCpuTime()
        val used = total - cpuSeen
        cpuSeen = total
        if (used > 0) add(context, CPU_MS, used)
    }

    private fun flush(context: Context, now: Long) {
        flushedAt = now
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val floor = LocalDate.now().minusDays(KEEP_DAYS).toString()
        prefs.edit().apply {
            for ((key, n) in held) putLong(key, prefs.getLong(key, 0L) + n)
            prefs.all.keys.filter { it < floor }.forEach { remove(it) }
        }.apply()
        held.clear()
    }

    /** One line per day for the diagnosis file: `2026-12-24 connects=12 cpu_ms=…`. */
    @Synchronized
    fun lines(context: Context): List<String> {
        flush(context, System.currentTimeMillis())
        val all = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
        return all.entries.groupBy { it.key.substringBefore(' ') }.toSortedMap().map { (day, counts) ->
            day + counts.sortedBy { it.key }.joinToString("") { " ${it.key.substringAfter(' ')}=${it.value}" }
        }
    }
}
