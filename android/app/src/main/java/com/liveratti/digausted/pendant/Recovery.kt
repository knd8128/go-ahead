package com.liveratti.digausted.pendant

/**
 * When to ask the pendant for its services again, and when the link itself is
 * the problem — ported from the author's earlier iOS client.
 *
 * It exists because a real unit was measured (2026-11-09, iOS) holding a link that
 * forwarded audio notifications and answered no GATT request at all. On this
 * radio the same shape is worse: with no audio subscription yet, the screen
 * says «Conectado» and nothing ever arrives.
 *
 * ⚠️⚠️ **A request nobody answered is not a request.** Three refusals, the
 * iPhone's: it never declares the pendant lacking (running out ends in
 * [Step.GiveUp], which the screen shows as «dejó de insistir», nothing more);
 * a relink is bounded and its budget survives the link it creates (only an
 * answer clears it); and it holds no clock — every decision takes `now`.
 */
class DiscoveryWatchdog {
    sealed class Step {
        data object Wait : Step()
        data class Ask(val attempt: Int) : Step()
        data class Relink(val afterAsks: Int) : Step()
        data object GiveUp : Step()
    }

    var asks = 0
        private set
    var relinks = 0
        private set
    private var askedAt: Long? = null

    /** One tick, on a connected link that is not [LinkReadiness.ready]. */
    fun step(now: Long): Step {
        askedAt?.let { at ->
            if (now - at < TIMEOUT_MS) return Step.Wait
            askedAt = null
        }
        if (asks >= ASKS_BEFORE_RELINK) {
            if (relinks >= MAX_RELINKS) return Step.GiveUp
            relinks += 1
            val after = asks
            asks = 0
            return Step.Relink(after)
        }
        asks += 1
        askedAt = now
        return Step.Ask(asks)
    }

    /** An ask the bridge made outside [step] (a resubscribe after the user's unmute): it counts. */
    fun asked(now: Long) {
        asks += 1
        askedAt = now
    }

    /** The link is ready. Everything starts over, relinks included. */
    fun answered() {
        askedAt = null
        asks = 0
        relinks = 0
    }

    /** A new link: fresh asks, NOT a fresh relink budget. */
    fun newLink() {
        askedAt = null
        asks = 0
    }

    val isAsking: Boolean get() = askedAt != null

    val hasGivenUp: Boolean
        get() = askedAt == null && asks >= ASKS_BEFORE_RELINK && relinks >= MAX_RELINKS

    companion object {
        /** Generous on purpose: a live link answers in milliseconds, and this covers MTU + discovery + reads. */
        const val TIMEOUT_MS = 8_000L
        const val ASKS_BEFORE_RELINK = 3
        const val MAX_RELINKS = 2
    }
}

/**
 * What «the link works» means on this member: not «connected», but audio
 * actually subscribed — confirmed by the CCCD write's own callback — or not
 * wanted (the user's mute), or a codec refusal already on screen.
 */
object LinkReadiness {
    fun ready(
        servicesSeen: Boolean,
        codecAccepted: Boolean,
        codecRefused: Boolean,
        muted: Boolean,
        audioSubscribed: Boolean,
    ): Boolean {
        if (!servicesSeen) return false
        if (codecRefused) return true
        if (!codecAccepted) return false
        return muted || audioSubscribed
    }
}

/**
 * GATT allows one operation in flight; this is the line they wait in.
 *
 * ⚠️ Every op carries a key and only the answer naming that key ends it, so the
 * late answer of an op already abandoned cannot end the one after it. And an op
 * whose answer never comes is abandoned after [TIMEOUT_MS] ([expire]): one lost
 * callback used to stall every read and subscription behind it, forever.
 */
class GattOps(private val clock: () -> Long) {
    private val line = ArrayDeque<Pair<String, () -> Boolean>>()

    var inFlight: String? = null
        private set
    private var startedAt = 0L

    var timedOut = 0
        private set

    fun enqueue(key: String, op: () -> Boolean) {
        line.addLast(key to op)
        if (inFlight == null) next()
    }

    fun done(key: String) {
        if (inFlight != key) return
        inFlight = null
        next()
    }

    /** Abandons the op in flight if it has waited too long. Returns whether it did. */
    fun expire(): Boolean {
        if (inFlight == null || clock() - startedAt < TIMEOUT_MS) return false
        timedOut += 1
        inFlight = null
        next()
        return true
    }

    fun clear() {
        line.clear()
        inFlight = null
    }

    private fun next() {
        while (line.isNotEmpty()) {
            val (key, op) = line.removeFirst()
            // An op the stack refused to start never calls back: skip it.
            if (op()) {
                inFlight = key
                startedAt = clock()
                return
            }
        }
    }

    companion object {
        const val TIMEOUT_MS = 5_000L
    }
}

/**
 * After a connection attempt that never came up (Android's 133, or an
 * `autoConnect` to an address the stack has not cached since reboot): wait,
 * doubling, before trying again — and after [FAILURES_BEFORE_SCAN] in a row,
 * look for that SAME pendant by scan instead of insisting on the cached
 * address. ⚠️ It never changes WHICH pendant: only «Olvidar este collar» does.
 *
 * Since 0.12.0 it also spaces out a link that keeps falling ([dropped]) and says how long the
 * passive wait lasts before one short look around ([passiveMs]).
 */
class ReconnectPolicy {
    data class Plan(val delayMs: Long, val viaScan: Boolean)

    private var current = MIN_MS
    private var failures = 0
    private var flaps = 0
    private var passive = PASSIVE_MIN_MS

    /**
     * How long to wait before connecting again after a link that was up for [livedMs]. One that
     * held for [STABLE_MS] is waited for at once: that is a walk to another room. One that fell
     * sooner is at the edge of range, and each reconnect there is a whole discovery for a few
     * seconds of audio: 5, 15, 30 and then 60 s (asked for by a user with 308 drops in a week).
     */
    fun dropped(livedMs: Long): Long {
        if (livedMs >= STABLE_MS) {
            flaps = 0
            return 0L
        }
        val wait = FLAP_WAITS_MS[minOf(flaps, FLAP_WAITS_MS.lastIndex)]
        flaps += 1
        return wait
    }

    /** The next passive wait: 5 min, doubling up to 30, until the pendant is back. */
    fun passiveMs(): Long = passive.also { passive = minOf(passive * 2, PASSIVE_MAX_MS) }

    fun failed(): Plan {
        failures += 1
        val wait = current
        current = minOf(current * 2, MAX_MS)
        return Plan(wait, viaScan = failures >= FAILURES_BEFORE_SCAN)
    }

    fun up() {
        current = MIN_MS
        failures = 0
        passive = PASSIVE_MIN_MS
    }

    companion object {
        const val MIN_MS = 2_000L
        const val MAX_MS = 5 * 60_000L
        const val FAILURES_BEFORE_SCAN = 3
        const val STABLE_MS = 60_000L
        val FLAP_WAITS_MS = listOf(5_000L, 15_000L, 30_000L, 60_000L)
        const val PASSIVE_MIN_MS = 5 * 60_000L
        const val PASSIVE_MAX_MS = 30 * 60_000L
    }
}

