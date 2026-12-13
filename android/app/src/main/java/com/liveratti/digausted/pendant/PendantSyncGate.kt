package com.liveratti.digausted.pendant

/**
 * "Automatic sync" and "Sync now": whether the offline sync may start on its own when the pendant
 * connects, or only when the user asks.
 *
 * Pure on purpose — the bridge it gates is Bluetooth and runs nowhere a test can reach, so the
 * decision lives here and the bridge only asks it. Where the [automatic] choice is stored is the
 * caller's business (settings); absent should mean ON, the stock app's default.
 *
 * - **Automatic (the default)**: one sync per link, plus the retries below.
 * - **Off**: nothing is read from the pendant's storage until the user asks for "Sync now".
 *   ⚠️ While the phone is connected the pendant stores NOTHING new (transport.c:1215-1229), so
 *   leaving it off does not grow the backlog; it only leaves what is already there on the pendant.
 * - **A request is one run**, honoured even after this link already synced once (the user tapped
 *   because they want it now), and spent when a run starts.
 *
 * **Retry on the same link.** "One sync per link" assumed a sync that stopped early would get its
 * next chance at the next connect. Production on the iPhone client refuted it: the pendant began
 * ending transfers without a DONE (the firmware has silent `storage_stop_transfer()` paths), the
 * sync stalled after 150–850 records and stopped [PendantSyncStopReason.TimedOut], and the link
 * then stayed up for hours — so nothing was read again and the pendant's backlog grew to about an
 * hour. A stop the pendant caused, with the link still up, now schedules another run: after
 * [RETRY_BASE], doubling while runs bring nothing home, capped at [RETRY_CAP], and back to the base
 * as soon as one makes progress. Only with the automatic sync on: with it off, the user decides
 * when the pendant is read.
 *
 * Mutable; confine to the bridge's thread.
 */
class PendantSyncGate(var automatic: Boolean = true) {
    var requested = false
        private set

    /** When a stopped run may be retried on this link; null = no retry owed. */
    var retryAt: Double? = null
        private set

    /** The wait the next scheduled retry will use. */
    var retryDelay: Double = RETRY_BASE
        private set

    /** Retries started on this link, for the diagnosis. */
    var retriesThisLink = 0
        private set

    /**
     * May a sync start now, as far as the switch and the user's taps go? (The bridge still needs
     * its own conditions: codec, clock, not paused.)
     */
    fun allowsStart(alreadyRanThisLink: Boolean, now: Double = 0.0): Boolean {
        if (requested) return true
        if (!automatic) return false
        if (!alreadyRanThisLink) return true
        val due = retryAt ?: return false
        return now >= due
    }

    /** The user's "Sync now". */
    fun request() {
        requested = true
    }

    /** A run started: the request, if any, is spent, and so is a retry. */
    fun started() {
        requested = false
        if (retryAt != null) retriesThisLink += 1
        retryAt = null
    }

    /**
     * A run ended. Stops the pendant caused, with the link still up, owe a retry; everything else
     * does not (a dropped link has the reconnect, a pause has the resume, a full store or a failed
     * write need the phone fixed first, and an unknown dialect must never be spoken to again).
     */
    fun ended(reason: PendantSyncStopReason?, madeProgress: Boolean, now: Double) {
        if (reason == null || !isRetryable(reason)) {
            retryAt = null
            retryDelay = RETRY_BASE
            return
        }
        if (madeProgress) retryDelay = RETRY_BASE
        retryAt = now + retryDelay
        retryDelay = minOf(RETRY_CAP, retryDelay * 2)
    }

    /** The link ended: the next link's first run is its own, not a retry. */
    fun linkEnded() {
        retryAt = null
        retryDelay = RETRY_BASE
        retriesThisLink = 0
    }

    companion object {
        /**
         * The first wait after a stop: long enough for a firmware that ended a transfer to settle,
         * short against a backlog read 300 records at a time.
         */
        const val RETRY_BASE = 20.0

        /**
         * The longest wait between retries that bring nothing home. Each retry costs two writes
         * (STOP, INFO), so a pendant that never answers is asked about twelve times an hour, not
         * hammered.
         */
        const val RETRY_CAP = 300.0

        /** The stops worth asking the same pendant again about. */
        fun isRetryable(reason: PendantSyncStopReason): Boolean = when (reason) {
            PendantSyncStopReason.TimedOut,
            PendantSyncStopReason.Inconsistent,
            is PendantSyncStopReason.Pendant -> true
            PendantSyncStopReason.LinkDropped,
            PendantSyncStopReason.QueueFull,
            PendantSyncStopReason.PersistFailed,
            PendantSyncStopReason.Paused,
            PendantSyncStopReason.Dialect -> false
        }
    }
}
