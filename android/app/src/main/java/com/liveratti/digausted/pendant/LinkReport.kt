package com.liveratti.digausted.pendant

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The week of the link read for a person (0.9.0): every time the pendant dropped, how long it
 * stayed away and what Android said, and the holes in the recorded audio. It answers a user who
 * saw «95 desconexiones esta semana» and asked whether the short blocks of audio come from the
 * reconnects or from the silence split. Pure: the screen and the shared file both read it.
 *
 * ⚠️ The GATT status is shown as Android gives it, with the meaning Android documents for it,
 * and never as who closed the link ([LinkLedger.classify]).
 */
object LinkReport {
    /** One loss of the link and, if it came back, when. */
    data class Outage(val downAt: Long, val upAt: Long?, val cause: LinkLedger.Cause, val reason: String?) {
        fun awayMs(now: Long): Long = (upAt ?: now) - downAt
    }

    /** The radio drops of the week, oldest first (the user's own switches are not drops). */
    fun outages(records: List<LinkLedger.Record>, now: Long): List<Outage> {
        val out = mutableListOf<Outage>()
        val sorted = records.sortedBy { it.at }
        sorted.forEachIndexed { i, r ->
            if (r.kind != LinkLedger.Kind.DOWN || r.cause != LinkLedger.Cause.RADIO) return@forEachIndexed
            if (r.at < now - LinkLedger.WINDOW_MS) return@forEachIndexed
            val up = sorted.drop(i + 1).firstOrNull { it.kind == LinkLedger.Kind.UP || it.kind == LinkLedger.Kind.DOWN }
            out += Outage(r.at, up?.takeIf { it.kind == LinkLedger.Kind.UP }?.at, r.cause!!, r.reason)
        }
        return out
    }

    /** How long the pendant was away, bucketed the way the screen says it. */
    enum class Away { UNDER_10S, UNDER_1MIN, UNDER_10MIN, LONGER }

    fun away(ms: Long): Away = when {
        ms < 10_000 -> Away.UNDER_10S
        ms < 60_000 -> Away.UNDER_1MIN
        ms < 10 * 60_000 -> Away.UNDER_10MIN
        else -> Away.LONGER
    }

    data class Summary(
        val drops: Int,
        val byAway: Map<Away, Int>,
        /** Android's GATT status, e.g. 8, with how many drops carried it. */
        val byCode: List<Pair<Int?, Int>>,
        /** The hour of the day (0–23) with the most drops, and how many. */
        val busiestHour: Pair<Int, Int>?,
    )

    fun summary(outages: List<Outage>, now: Long, zone: ZoneId): Summary {
        val byAway = Away.entries.associateWith { a -> outages.count { away(it.awayMs(now)) == a } }
        val byCode = outages.groupingBy { code(it.reason) }.eachCount().toList().sortedByDescending { it.second }
        val hours = outages.groupingBy { Instant.ofEpochMilli(it.downAt).atZone(zone).hour }.eachCount()
        val busiest = hours.maxByOrNull { it.value }?.toPair()
        return Summary(outages.size, byAway, byCode, busiest)
    }

    /** The GATT status in a reason such as «GATT 8», or null. */
    fun code(reason: String?): Int? = reason?.let { Regex("""GATT (\d+)""").find(it)?.groupValues?.get(1)?.toIntOrNull() }

    /** A hole in the recorded audio of a day: from the end of one chunk to the start of the next. */
    data class Hole(val fromMs: Long, val toMs: Long) {
        val lengthMs get() = toMs - fromMs
    }

    /**
     * The holes of at least [minMs] between a day's chunks (start, duration in epoch ms). The
     * cutter's own rounding leaves a few milliseconds; a reconnect leaves seconds.
     */
    fun holes(chunks: List<Pair<Long, Long>>, minMs: Long = 5_000L): List<Hole> {
        val sorted = chunks.sortedBy { it.first }
        val out = mutableListOf<Hole>()
        for (i in 1 until sorted.size) {
            val end = sorted[i - 1].first + sorted[i - 1].second
            val next = sorted[i].first
            if (next - end >= minMs) out += Hole(end, next)
        }
        return out
    }

    /**
     * The file a user shares to whoever maintains the app: technical and in English like a log,
     * with no audio and no words of any conversation — only times, lengths and Android's codes.
     * [days] is each recorded day with its chunks (start, duration) and its conversations or
     * stretches of audio (start, end).
     */
    fun text(
        records: List<LinkLedger.Record>,
        days: List<Triple<String, List<Pair<Long, Long>>, List<Pair<Long, Long>>>>,
        now: Long,
        zone: ZoneId,
        header: List<String>,
    ): String {
        val clock = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zone)
        val outages = outages(records, now)
        val s = summary(outages, now, zone)
        return buildString {
            appendLine("Go Ahead link report")
            header.forEach { appendLine(it) }
            appendLine("generated ${clock.format(Instant.ofEpochMilli(now))}")
            appendLine()
            appendLine("radio drops in the last 7 days: ${s.drops}")
            s.byAway.forEach { (a, n) -> appendLine("  back in ${a.name.lowercase()}: $n") }
            s.byCode.forEach { (c, n) -> appendLine("  GATT ${c ?: "?"}: $n") }
            s.busiestHour?.let { (h, n) -> appendLine("  busiest hour: %02d:00 ($n)".format(h)) }
            appendLine()
            appendLine("link records (time, kind, cause, reason)")
            for (r in records.sortedBy { it.at }) {
                appendLine("${clock.format(Instant.ofEpochMilli(r.at))}  ${r.kind}  ${r.cause ?: "-"}  ${r.reason ?: "-"}")
            }
            for ((day, chunks, pieces) in days) {
                appendLine()
                appendLine("day $day: ${chunks.size} chunks, ${chunks.sumOf { it.second } / 1000} s of audio")
                val holes = holes(chunks)
                appendLine("  holes >= 5 s: ${holes.size}")
                holes.forEach { appendLine("  hole ${clock.format(Instant.ofEpochMilli(it.fromMs))} -> ${it.lengthMs / 1000} s") }
                appendLine("  conversations: ${pieces.size}")
                pieces.forEach { (a, b) -> appendLine("  piece ${clock.format(Instant.ofEpochMilli(a))} ${(b - a) / 1000} s") }
            }
        }
    }
}
