package com.liveratti.digausted.pendant

import android.content.Context
import android.util.Log
import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.transcription.TranscriptStore
import java.io.File
import java.util.UUID

/**
 * The offline sync on the bridge's side (ADR 0006): which dialect, when a run may start, where
 * what comes home is filed. The protocol itself is in the pure engines ([PendantOfflineSync],
 * [PendantFileSync]); this class has no Bluetooth either — the bridge reads, writes and forwards
 * notifications, and calls in on its own thread.
 *
 * What comes home is filed as ordinary chunks at the pendant's own time, each listed late in
 * [TranscriptStore] BEFORE it is written, so no pass of the transcriber's cursor can hear it first.
 * No place is recorded for it: the phone was not there.
 */
class OfflineSync(
    context: Context,
    private val store: AudioStore,
    private val transcripts: TranscriptStore,
    /** Writes one command to the storage control characteristic, in order, with response. */
    private val send: (ByteArray) -> Unit,
    private val onView: (OfflineView) -> Unit,
) {
    private val app = context.applicationContext
    private val dir = app.noBackupFilesDir
    private val cursors = FileBackedFileCursors(File(dir, CURSORS_FILE)) { Log.i(TAG, it) }
    private val gate = PendantSyncGate(automatic = true)

    private var engine: PendantSyncEngine? = null
    private var ranThisLink = false
    private var firmware: String? = null
    private var firmwareKnown = false
    private var controlSubscribed = false
    private var clockSet = false

    val active: Boolean get() = engine?.phase?.isActive == true

    // -- what the bridge tells it ------------------------------------------------------------

    /** The firmware revision string, or null when the pendant has none to read. */
    fun firmware(revision: String?) {
        firmware = revision?.trim()?.takeIf { it.isNotEmpty() }
        firmwareKnown = true
    }

    fun clockWritten() {
        clockSet = true
    }

    fun controlSubscribed() {
        controlSubscribed = true
    }

    fun handle(value: ByteArray) {
        val e = engine ?: return
        e.handle(value)
        after(e)
    }

    /** About once a second while [active], and on every bridge tick. */
    fun tick(silenced: Boolean) {
        engine?.let { e ->
            if (silenced && e.phase.isActive) e.pause() else e.tick()
            after(e)
        }
        maybeStart(silenced)
    }

    fun linkDropped() {
        engine?.let { e ->
            if (e.phase.isActive) {
                e.linkDropped()
                after(e)
            }
        }
        engine = null
        gate.linkEnded()
        ranThisLink = false
        firmware = null
        firmwareKnown = false
        controlSubscribed = false
        clockSet = false
    }

    // -- inside ------------------------------------------------------------------------------

    private fun maybeStart(silenced: Boolean) {
        // ⚠️ Nothing is read from the pendant during a pause; and nothing until the dialect is
        // known, because the same byte reads in one firmware and deletes in the other.
        if (silenced || !firmwareKnown || !controlSubscribed || !clockSet) return
        if (engine?.phase?.isActive == true) return
        val now = nowS()
        if (!gate.allowsStart(ranThisLink, now)) return
        val e = when (OmiStorageDialect.forFirmware(firmware)) {
            OmiStorageDialect.RING -> PendantOfflineSync(
                send = send,
                persist = ::persist,
                room = ::room,
                savedFrontier = readFrontier(),
                onAdvanced = ::saveFrontier,
                log = { Log.i(TAG, it) },
            )
            OmiStorageDialect.FILES -> PendantFileSync(
                send = send,
                persist = ::persist,
                room = ::room,
                cursors = cursors,
                log = { Log.i(TAG, it) },
            )
        }
        Log.i(TAG, "offline sync starts, firmware ${firmware ?: "unknown"}")
        engine = e
        ranThisLink = true
        gate.started()
        e.start()
        after(e)
    }

    private fun after(e: PendantSyncEngine) {
        val at = System.currentTimeMillis()
        when (val phase = e.phase) {
            PendantSyncPhase.Finished -> {
                if (engine === e) engine = null
                gate.ended(null, e.recordsDone > 0, nowS())
                Log.i(TAG, "offline sync finished: ${e.recordsDone} records, ${e.secondsSynced} s")
                onView(
                    if (e.recordsDone > 0) OfflineView(OfflineView.State.DONE, seconds = e.secondsSynced, atMs = at)
                    else OfflineView(OfflineView.State.NOTHING, atMs = at),
                )
            }
            is PendantSyncPhase.Stopped -> {
                if (engine === e) engine = null
                gate.ended(phase.reason, e.recordsDone > 0, nowS())
                // A pause holds the sync; the resume owes it a run on this same link.
                if (phase.reason == PendantSyncStopReason.Paused) ranThisLink = false
                Log.i(TAG, "offline sync stopped: ${phase.reason} after ${e.recordsDone} records")
                onView(OfflineView.stopped(phase.reason, e.secondsSynced, at))
            }
            else -> if (phase.isActive) {
                val percent = ((e.progress ?: 0.0) * 100).toInt().coerceIn(0, 100)
                onView(OfflineView(OfflineView.State.RUNNING, percent = percent, seconds = e.secondsSynced, atMs = at))
            }
        }
    }

    /** Durable before it returns, late-listed before it is written. */
    private fun persist(chunks: List<ChunkCutter.Chunk>): Boolean {
        var ok = true
        for (chunk in chunks) {
            if (chunk.packets.isEmpty()) continue
            val startMs = Math.round(chunk.startedAt * 1000)
            transcripts.addLate(store.dayOf(startMs), startMs)
            if (!synchronized(store) { store.file(chunk) }) ok = false
            // A past day already all in Drive is no longer all in Drive (0.12.0).
            com.liveratti.digausted.drive.DriveCopy.reopen(app, store.dayOf(startMs))
        }
        if (chunks.isNotEmpty()) {
            com.liveratti.digausted.transcription.SpeechMarker.onChunk(app)
            com.liveratti.digausted.drive.DriveJob.afterAudio(app)
        }
        return ok
    }

    /** Bytes the store can still take before it is low on space, in the engines' unit. */
    private fun room(): Int =
        (store.root.usableSpace - AudioStore.LOW_SPACE_BYTES).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    private fun readFrontier(): PendantOfflineSync.Frontier? = try {
        val (id, seq) = File(dir, FRONTIER_FILE).readText().trim().split(" ")
        PendantOfflineSync.Frontier(id.toULong(), seq.toULong())
    } catch (_: Exception) {
        null
    }

    private fun saveFrontier(f: PendantOfflineSync.Frontier) {
        val tmp = File(dir, ".$FRONTIER_FILE.tmp")
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write("${f.ringId} ${f.seq}".toByteArray())
                out.fd.sync()
            }
            tmp.renameTo(File(dir, FRONTIER_FILE))
        } catch (e: Exception) {
            Log.w(TAG, "frontier not saved", e)
        }
    }

    private fun nowS(): Double = System.currentTimeMillis() / 1000.0

    companion object {
        private const val TAG = "digausted.offline"
        private const val CURSORS_FILE = "offline-file-cursors.txt"
        private const val FRONTIER_FILE = "offline-ring-frontier.txt"

        /** Device Information: the firmware revision picks the dialect. */
        val DEVICE_INFO: UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
        val FIRMWARE_REVISION: UUID = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb")

        /** What the bridge may write only while the user has the sync on (ADR 0006). */
        val WRITABLE: Set<UUID> = setOf(OmiStorage.TIME_WRITE, OmiStorage.CONTROL)

        /** A run reads at about real time; the engines' stall clock wants a tick each second. */
        const val TICK_MS = 1_000L
    }
}
