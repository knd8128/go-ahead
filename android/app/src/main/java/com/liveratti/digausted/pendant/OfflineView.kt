package com.liveratti.digausted.pendant

/**
 * What the settings screen says about the offline sync (ADR 0006), in the user's terms: running
 * with a percentage, the last result, or why it stopped. One vocabulary for both dialects.
 */
data class OfflineView(
    val state: State,
    /** 0–100 while running. */
    val percent: Int = 0,
    /** Audio brought home by the last (or current) sync. */
    val seconds: Double = 0.0,
    /** When that state was reached, epoch ms. */
    val atMs: Long = 0,
) {
    enum class State { RUNNING, DONE, NOTHING, INTERRUPTED, UNREADABLE, FULL }

    companion object {
        /** The engine's stop, as the user reads it. */
        fun stopped(reason: PendantSyncStopReason, seconds: Double, atMs: Long): OfflineView = OfflineView(
            when (reason) {
                PendantSyncStopReason.Dialect -> State.UNREADABLE
                PendantSyncStopReason.QueueFull, PendantSyncStopReason.PersistFailed -> State.FULL
                else -> State.INTERRUPTED
            },
            seconds = seconds,
            atMs = atMs,
        )
    }
}
