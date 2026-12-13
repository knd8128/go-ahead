package com.liveratti.digausted.pendant

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

// The pendant's offline buffer on the FILE dialect — the firmware of units shipped with Omi CV1
// **fw 3.0.19** (and ≤ 3.0.20), where the stored audio is a directory of files instead of the
// ring in OmiStorage.kt.
//
// Every byte layout below is read from the vendor source at the tag that reports that revision,
// `Omi_CV1_v3.0.19` (commit `b3955bb`), paths relative to github.com/BasedHardware/omi:
//
//   FW = omi/firmware/omi/src
//
// What the firmware does, in short:
//
// - It records offline, and `omi.conf` compiles that in (`CONFIG_OMI_ENABLE_OFFLINE_STORAGE=y`).
//   While NO phone is subscribed to the audio characteristic, the pusher packs each 20 ms Opus
//   frame into a 440-byte block and appends it to the open file (FW/lib/core/transport.c:
//   1228-1240 → `write_to_storage`, 1134-1167). The packing is the SAME function the ring uses,
//   so `OmiStorage.frames` parses it.
// - A file is named for the UTC second it was created, in hex (`%08X.txt`, FW/sd_card.c:881), and
//   a new one opens every **30 minutes** (`FILE_ROTATION_INTERVAL_MS`, sd_card.h:13; rotation at
//   sd_card.c:364). Up to 100 files and 480 MB (sd_card.h:9, 12) — about 33 hours of audio, after
//   which it stops recording rather than overwrite (transport.c:1236-1240).
// - While its clock is unset it still records, into `TMP_xxxxxxxx_xxxx.txt` (sd_card.c:884-888),
//   and renames that file to its real time when a phone sets the clock, back-dated by the elapsed
//   uptime (sd_card.c:1124-1161). A TMP file still in the listing parses to timestamp 0
//   (`strtoul` of its name, storage.c:323) and is placed by estimate here.
//
// ⚠️⚠️ The cost of this dialect, and the one thing to say out loud: **there is one timestamp per
// FILE, not one per block.** The ring stamps every 444-byte record with its own second; here the
// only clock fact is when the file was created. And because the microphone sleeps in silence and
// stores nothing (`CONFIG_OMI_ENABLE_VAD_GATE=y`, FW/mic.c:445-448), the frames inside a file are
// contiguous audio that may span half an hour of wall time. So everything read here is placed **as
// early as it could possibly have happened**: the file's own second, then 20 ms per frame. Never
// late, never in the future, ordered correctly — but a talk at the end of a file can be filed up
// to [OmiFileStorage.ROTATION_SECONDS] early, and two talks in one file arrive glued into one.
// [PendantFileSync.PLACEMENT_WINDOW] is that bound. The fix is not a cleverer parse, it is fw
// 3.0.21.
//
// ⚠️ Custody, where this dialect is BETTER than the ring: the firmware deletes a file only when
// it has pushed all of it (storage.c:712-726), and it skips the file it is still recording into.
// Until then nothing is lost, so an interrupted read resumes from OUR durable offset
// (`CMD_READ_FILE` takes one, storage.c:412-421) instead of trusting the pendant's. **This side
// never sends a delete.** `CMD_DELETE_FILE` (0x12) is not in [OmiFileStorage] at all, and a test
// asserts no command this machine can emit starts with that byte: the firmware's own auto-delete
// is the only thing that frees audio, and it runs after it has sent every byte.
//
// The storage service and its control characteristic are the same UUIDs as the ring dialect
// ([OmiStorage.SERVICE], [OmiStorage.CONTROL]).

/** The file-dialect constants, each with the line it was read from. */
object OmiFileStorage {
    // Commands (FW/lib/core/storage.c:30-35).
    /** `CMD_STOP_SYNC`: ends a transfer that may still be streaming. */
    internal const val CMD_STOP = 0x03

    /**
     * `CMD_LIST_FILES`, 1 byte. Answered by the storage thread, which refreshes the cache first
     * (storage.c:407-410, 625-637).
     */
    internal const val CMD_LIST = 0x10

    /** `CMD_READ_FILE` `[0x11][index u8][offset u32 BE]`, 6 bytes (storage.c:412-421; a 2-byte form means offset 0). */
    internal const val CMD_READ = 0x11
    // ⚠️⚠️ `CMD_DELETE_FILE` (0x12) is deliberately absent — see the header.

    // Statuses (storage.c:37-40 and the transfer's own end marker).
    const val STATUS_OK = 0
    const val STATUS_INVALID_COMMAND = 6
    const val STATUS_FILE_NOT_FOUND = 7
    const val STATUS_INDEX_OUT_OF_RANGE = 8
    const val STATUS_NOT_READY = 9

    /**
     * The one-byte `100` the storage thread sends when a file has been pushed whole — and, in the
     * same breath, auto-deleted (storage.c:712-732).
     */
    const val STATUS_FILE_DONE = 100

    /** One stored block: `MAX_WRITE_SIZE` (FW/lib/core/sd_card.h:10). A file is a concatenation of these, with no stamp in front of them. */
    const val BLOCK_BYTES = 440

    /** One listing entry: `[ts u32 BE][size u32 BE]` (`STORAGE_FILE_LIST_ENTRY_SIZE`, storage.c:41, built at 323-335). */
    internal const val LIST_ENTRY_BYTES = 8

    /**
     * The most files one listing can carry — the firmware caps it by that and by the MTU
     * (`STORAGE_LIST_MAX_FILES_PER_RESPONSE`, storage.c:40, 308-310), so a listing is "the oldest
     * N", never "all".
     */
    internal const val MAX_FILES_PER_LISTING = 50

    /**
     * How far a file's own second can be from when its last audio happened: the rotation interval
     * (sd_card.h:13). The honest bound on every placement this dialect produces.
     */
    const val ROTATION_SECONDS: Double = 30.0 * 60.0

    internal fun listCommand(): ByteArray = byteArrayOf(CMD_LIST.toByte())

    internal fun stopCommand(): ByteArray = byteArrayOf(CMD_STOP.toByte())

    /**
     * `[0x11][index][offset u32 BE]`. ⚠️ The offset must be a multiple of [BLOCK_BYTES] or the
     * bytes that come back do not start on a block boundary and parse as noise; [PendantFileSync]
     * only ever persists — and so only ever resumes at — whole blocks.
     */
    internal fun readCommand(index: Int, offset: Long): ByteArray =
        byteArrayOf(CMD_READ.toByte(), index.toByte()) + OmiBytes.be32Bytes(offset)
}

/** One file the pendant holds, as a listing entry describes it. */
data class OmiStoredFile(
    /**
     * The UTC second the file was created, from its hex name. **0 means a `TMP_` file**: it was
     * recorded before any phone set the pendant's clock and carries no usable time (storage.c:323
     * `strtoul`).
     */
    val timestamp: Long,
    /**
     * Its bytes right now. For the file the pendant is still recording into, the firmware
     * substitutes the live size (sd_card.c:1091-1099), so this grows between listings.
     */
    val size: Long,
) {
    /** 440-byte blocks, the unit [PendantSyncEngine] counts in. */
    val blocks: Long get() = size / OmiFileStorage.BLOCK_BYTES
}

/**
 * The answer to `CMD_LIST_FILES`: `[count][ts u32 BE][size u32 BE]…`, **oldest first** (sorted by
 * the hex name, sd_card.c:976-984), or a single `0` byte when the pendant holds nothing
 * (storage.c:294-298).
 *
 * The parse is strict on purpose: it is the one gate that decides we are talking to a file-dialect
 * pendant at all ([OmiStorageDialect]), so a length that does not match the count exactly is a
 * refusal, not a best-effort read.
 */
data class OmiFileListing(val files: List<OmiStoredFile>) {
    val isEmpty: Boolean get() = files.isEmpty()

    /** Blocks across every file listed. */
    val blocks: Long get() = files.sumOf { it.blocks }

    companion object {
        fun parse(data: ByteArray): OmiFileListing? {
            if (data.isEmpty()) return null
            val count = OmiBytes.u8(data, 0)
            if (count > OmiFileStorage.MAX_FILES_PER_LISTING ||
                data.size != 1 + count * OmiFileStorage.LIST_ENTRY_BYTES
            ) {
                return null
            }
            val files = ArrayList<OmiStoredFile>(count)
            for (i in 0 until count) {
                val base = 1 + i * OmiFileStorage.LIST_ENTRY_BYTES
                files.add(OmiStoredFile(OmiBytes.be32(data, base), OmiBytes.be32(data, base + 4)))
            }
            return OmiFileListing(files)
        }
    }
}

/**
 * The 16-byte status read, as the FILE dialect fills it: four native (little-endian)
 * `uint32_t`s, of which only the first two mean anything — `[total used bytes][file count][0][0]`
 * (storage.c:159-172, where `free_bytes` and the status flags are hard-coded 0 with a TODO).
 *
 * ⚠️⚠️ Word 2 is a FILE COUNT here and UNREAD RECORDS on the ring ([OmiStorageStatus]). Reading
 * one as the other is how a pendant holding two half-hour files came to say "≈ 0 s waiting":
 * whoever reads these bytes must know which firmware wrote them.
 */
data class OmiFileStorageStatus(val usedBytes: Long, val fileCount: Long) {
    /** 440-byte blocks waiting, the unit [PendantSyncEngine] counts in. */
    val blocks: Long get() = usedBytes / OmiFileStorage.BLOCK_BYTES

    companion object {
        fun parse(data: ByteArray): OmiFileStorageStatus? {
            if (data.size < 16) return null
            return OmiFileStorageStatus(OmiBytes.le32(data, 0), OmiBytes.le32(data, 4))
        }
    }
}

/** Bytes of a file already durable on the phone, and how many frames those bytes held. */
data class FileCursor(val bytes: Long, val frames: Int)

/**
 * Where a half-read file is remembered, so the next connect resumes instead of starting over.
 * Keyed by the file's own timestamp, which is its name.
 *
 * ⚠️ `TMP_` files (timestamp 0) are NOT remembered: they all share that key, and our bridge sets
 * the pendant's clock on every connect, so one exists only if it recorded before ever meeting a
 * phone. They are read from the start each time.
 */
interface PendantFileCursorStore {
    /**
     * Bytes of this file already durable on the phone, and how many frames those bytes held (the
     * frame count is what places the rest on the clock). Always a whole number of blocks.
     */
    fun cursor(timestamp: Long): FileCursor?

    fun setCursor(timestamp: Long, bytes: Long, frames: Int)

    fun forgetCursor(timestamp: Long)
}

/** Cursors that live only as long as the process: for tests, and for a bridge that does not need to resume across restarts. */
class InMemoryFileCursors : PendantFileCursorStore {
    private val saved = LinkedHashMap<Long, FileCursor>()

    @Synchronized
    override fun cursor(timestamp: Long): FileCursor? =
        if (timestamp == 0L) null else saved[timestamp]?.takeIf { it.bytes > 0 }

    @Synchronized
    override fun setCursor(timestamp: Long, bytes: Long, frames: Int) {
        if (timestamp == 0L) return
        saved[timestamp] = FileCursor(bytes, frames)
        trim(saved)
    }

    @Synchronized
    override fun forgetCursor(timestamp: Long) {
        saved.remove(timestamp)
    }

    companion object {
        /**
         * A pendant holds at most 100 files (sd_card.h:12); keeping the newest 100 cursors means
         * a long-dead file cannot squat here.
         */
        const val MAX_CURSORS = 100

        internal fun trim(map: MutableMap<Long, FileCursor>) {
            if (map.size <= MAX_CURSORS) return
            for (key in map.keys.sorted().take(map.size - MAX_CURSORS)) map.remove(key)
        }
    }
}

/**
 * Cursors kept in one small text file (`<timestamp> <bytes> <frames>` per line), rewritten whole
 * and atomically on every change: temp file in the same directory, fsync, rename over the old one.
 * The bridge calls it after the audio it points at is already durable, so a torn write can only
 * lose a cursor (the file is read again from an earlier offset, never skipped).
 */
class FileBackedFileCursors(
    private val file: File,
    private val log: (String) -> Unit = {},
) : PendantFileCursorStore {
    private val saved = LinkedHashMap<Long, FileCursor>()

    init {
        load()
    }

    @Synchronized
    override fun cursor(timestamp: Long): FileCursor? =
        if (timestamp == 0L) null else saved[timestamp]?.takeIf { it.bytes > 0 }

    @Synchronized
    override fun setCursor(timestamp: Long, bytes: Long, frames: Int) {
        if (timestamp == 0L) return
        saved[timestamp] = FileCursor(bytes, frames)
        InMemoryFileCursors.trim(saved)
        write()
    }

    @Synchronized
    override fun forgetCursor(timestamp: Long) {
        if (saved.remove(timestamp) != null) write()
    }

    private fun load() {
        val lines = try {
            if (file.isFile) file.readLines() else return
        } catch (e: IOException) {
            log("pendant file cursors: unreadable (${e.message}); starting empty")
            return
        }
        for (line in lines) {
            val parts = line.trim().split(' ')
            if (parts.size != 3) continue
            val ts = parts[0].toLongOrNull() ?: continue
            val bytes = parts[1].toLongOrNull() ?: continue
            val frames = parts[2].toIntOrNull() ?: continue
            if (ts != 0L && bytes > 0) saved[ts] = FileCursor(bytes, frames)
        }
        InMemoryFileCursors.trim(saved)
    }

    /** Atomic: a reader (or a crash) sees the old file or the new one, never half of either. */
    private fun write() {
        val text = saved.entries.joinToString(separator = "") { (ts, c) -> "$ts ${c.bytes} ${c.frames}\n" }
        val parent = file.absoluteFile.parentFile
        try {
            parent?.mkdirs()
            val temp = File(parent, file.name + ".tmp")
            FileOutputStream(temp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            java.nio.file.Files.move(
                temp.toPath(),
                file.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (e: IOException) {
            // The audio is already durable; losing a cursor only means reading some of it again.
            log("pendant file cursors: write failed (${e.message})")
        }
    }
}

/**
 * Puts a file's audio on the clock: the file's own second, then 20 ms per frame — **the earliest
 * the audio could have happened**, for the reason in this file's header. A file with no usable
 * time (timestamp 0), or one stamped in the future, is placed by the same estimate the ring path
 * uses: now, minus what is still waiting.
 */
internal class OmiFilePlacement {
    var estimatedBlocks = 0
        private set
    var untrustedBlocks = 0
        private set

    /**
     * Where the frame at [framesBefore] of [file] goes. [pendingSeconds] is the audio still unread
     * across every file, which is what turns "now" into a usable estimate.
     */
    fun start(
        file: OmiStoredFile,
        framesBefore: Int,
        blocks: Int,
        now: Double,
        pendingSeconds: Double,
    ): Double {
        val within = framesBefore.toDouble() * OmiStorage.FRAME_SECONDS
        if (file.timestamp == 0L) {
            estimatedBlocks += blocks
            return maxOf(0.0, now - pendingSeconds) + within
        }
        val stamped = file.timestamp.toDouble()
        if (stamped > now + FUTURE_SLACK) {
            untrustedBlocks += blocks
            return maxOf(0.0, now - pendingSeconds) + within
        }
        return stamped + within
    }

    companion object {
        /**
         * A stamp this far past the phone's clock is a pendant clock that went wrong, not audio
         * from the future. One second of slack for truncation plus a little for drift between the
         * two clocks.
         */
        const val FUTURE_SLACK = 30.0
    }
}

/**
 * The offline-sync state machine for the FILE dialect. Same contract, same vocabulary and the same
 * "no Bluetooth in it" rule as [PendantOfflineSync], so it is driven by byte fixtures in tests.
 *
 * The loop: STOP (end a transfer a killed process may have left running) → LIST → pick the oldest
 * file with bytes we do not have → READ it from our own durable offset → (status 0, then
 * `[ts][audio]` notifications…, then `100`) → LIST again, because a completed file was deleted and
 * every index after it moved — until no file has anything left.
 *
 * Audio is written durably as it arrives, one ~30 s chunk at a time, and the cursor advances only
 * behind an fsync. On anything unexpected — a status that is not 0, a stamp that is not the file's,
 * a stall, a dropped link, the user's pause, a full store — it keeps what it received, sends STOP so
 * the firmware does not finish (and therefore does not delete) a file nobody is receiving, and
 * stops. What it did not read is still on the pendant.
 *
 * @param send writes one command to the CONTROL characteristic ([OmiStorage.CONTROL], write with response).
 * @param persist writes chunks DURABLY (fsync) and returns true only once they are on disk.
 * @param room bytes the store can still take, in the unit of [OmiStorage.QUEUE_BYTES_PER_RECORD].
 * @param now the phone's clock, epoch seconds.
 * @param cursors where half-read files are remembered across connects.
 */
class PendantFileSync(
    private val send: (ByteArray) -> Unit,
    private val persist: (List<ChunkCutter.Chunk>) -> Boolean,
    private val room: () -> Int,
    private val now: () -> Double = { System.currentTimeMillis() / 1000.0 },
    private val cursors: PendantFileCursorStore,
    private val log: (String) -> Unit = {},
) : PendantSyncEngine {

    override var phase: PendantSyncPhase = PendantSyncPhase.Idle
        private set
    override var recordsAtStart: Long = 0
        private set
    override var recordsDone: Long = 0
        private set

    /** Files are cut per notification against their own stamp, never resynced: nothing is skipped on this dialect. */
    override val skippedBytes: Int get() = 0
    override var secondsSynced: Double = 0.0
        private set
    override val estimatedRecords: Int get() = placement.estimatedBlocks
    override val untrustedClockRecords: Int get() = placement.untrustedBlocks

    /**
     * The file dialect's status read cannot say (`free_bytes` and the flags are hard-coded 0,
     * storage.c:165-169), and a full pendant stops recording rather than overwrite, so nothing is
     * ever lost this way.
     */
    override val overwrittenRecords: Long get() = 0

    override val progress: Double?
        get() = if (recordsAtStart > 0) minOf(1.0, recordsDone.toDouble() / recordsAtStart.toDouble()) else null

    /** The listing the pendant last sent, for the screen. */
    var lastListing: OmiFileListing? = null
        private set

    /** The file being read, its index in the listing that named it, and where in it we are. */
    private var current: OmiStoredFile? = null
    private var currentIndex = 0

    /** Bytes of the current file already durable (its resume point). */
    private var durableBytes = 0L

    /** Frames inside the current file up to [durableBytes]. */
    private var durableFrames = 0

    /** Blocks parsed but not yet durable, and their frames. */
    private var pendingBlocks = 0
    private var pendingFrames = 0

    /** Bytes of the current file received so far, including the partial block still in [buffer]. */
    private var receivedBytes = 0L

    private var buffer = ByteArray(0)
    private val placement = OmiFilePlacement()
    private var openStart = 0.0
    private var openFrames = ArrayList<ByteArray>()
    private var ready = ArrayList<ChunkCutter.Chunk>()

    /**
     * Files finished this link whose bytes the pendant still holds — the one it is recording into
     * is not deleted (storage.c:722-726), so without this the next listing would hand it back
     * forever.
     */
    private val finishedButKept = HashSet<Long>()

    /** Audio still waiting across every file, kept for the "now minus what is left" estimate. */
    private var pendingSeconds = 0.0
    private var listings = 0
    private var transferOpen = false
    private var awaitingStopAck = false
    private var lastActivity = 0.0

    // -- Events -------------------------------------------------------------------------------

    override fun start() {
        if (phase.isActive) return
        phase = PendantSyncPhase.AskingInfo
        touch()
        // Writes are ordered and the firmware answers STOP from the write handler itself
        // (storage.c:459-462, 487-495), so its one-byte ack arrives before the listing the
        // storage thread builds.
        awaitingStopAck = true
        send(OmiFileStorage.stopCommand())
        send(OmiFileStorage.listCommand())
    }

    override fun pause() {
        if (!phase.isActive) return
        stop(PendantSyncStopReason.Paused)
    }

    override fun handle(value: ByteArray) {
        if (!phase.isActive) return
        touch()
        when (phase) {
            PendantSyncPhase.AskingInfo -> handleWhileListing(value)
            PendantSyncPhase.Reading -> handleWhileReading(value)
            else -> Unit
        }
    }

    override fun linkDropped() {
        if (!phase.isActive) return
        // Nothing was deleted: the firmware only deletes a file it finished sending, and a
        // dropped link cuts the transfer short (storage.c:678-685). What is durable is durable;
        // the rest is still on the pendant, and the cursor says where to resume.
        transferOpen = false
        stop(PendantSyncStopReason.LinkDropped)
    }

    override fun tick() {
        if (!phase.isActive || now() - lastActivity < PendantOfflineSync.STALL_TIMEOUT) return
        stop(PendantSyncStopReason.TimedOut)
    }

    // -- Listing ------------------------------------------------------------------------------

    private fun handleWhileListing(value: ByteArray) {
        if (value.size == 1) {
            val status = OmiBytes.u8(value, 0)
            if (awaitingStopAck && status == OmiFileStorage.STATUS_OK) {
                // The STOP being acknowledged, not an empty listing.
                awaitingStopAck = false
                return
            }
            if (status != OmiFileStorage.STATUS_OK) {
                stop(PendantSyncStopReason.Pendant(status))
                return
            }
            // A real empty listing: it holds nothing.
            take(OmiFileListing(emptyList()))
            return
        }
        awaitingStopAck = false
        val listing = OmiFileListing.parse(value)
        if (listing == null) {
            // Not a listing, and in this dialect nothing else can arrive here: we are not talking
            // to the firmware we think we are.
            stop(PendantSyncStopReason.Dialect)
            return
        }
        take(listing)
    }

    private fun take(listing: OmiFileListing) {
        lastListing = listing
        listings += 1
        if (listings > MAX_LISTINGS) {
            phase = PendantSyncPhase.Finished
            return
        }
        pendingSeconds = pending(listing)
        if (recordsAtStart == 0L) recordsAtStart = pendingBlocksTotal(listing)
        val next = nextFile(listing)
        if (next == null) {
            phase = PendantSyncPhase.Finished
            return
        }
        read(next.first, next.second)
    }

    /**
     * The oldest file that still has bytes we do not have. Indices are positions in THIS listing
     * (storage.c:348-357 reads `sync_file_list[index]`), which is why a new listing is taken after
     * every completed file.
     */
    private fun nextFile(listing: OmiFileListing): Pair<OmiStoredFile, Int>? {
        for ((index, file) in listing.files.withIndex()) {
            if (index > 0xFF) break
            if (file.timestamp != 0L && file.timestamp in finishedButKept) continue
            val have = cursors.cursor(file.timestamp)?.bytes ?: 0L
            // A whole number of blocks is all that can be parsed, and `remaining == 0` makes the
            // firmware answer nothing at all (storage.c:360-364), which would only stall us.
            if (file.size < have + OmiFileStorage.BLOCK_BYTES) continue
            return file to index
        }
        return null
    }

    private fun pending(listing: OmiFileListing): Double =
        // 440 bytes hold five 80-byte frames with their length bytes
        // (OmiStorage.ESTIMATED_SECONDS_PER_RECORD); VBR frames shrink in silence, so this is a
        // floor, which is what an "at least this much is waiting" estimate wants.
        pendingBlocksTotal(listing).toDouble() * OmiStorage.ESTIMATED_SECONDS_PER_RECORD

    private fun pendingBlocksTotal(listing: OmiFileListing): Long =
        listing.files.sumOf { file ->
            val have = cursors.cursor(file.timestamp)?.bytes ?: 0L
            if (file.size > have) (file.size - have) / OmiFileStorage.BLOCK_BYTES else 0L
        }

    // -- Reading ------------------------------------------------------------------------------

    private fun read(file: OmiStoredFile, index: Int) {
        val cursor = cursors.cursor(file.timestamp)
        // One chunk's worth of room, or reading is just handing the pendant's audio to the disk
        // cap to evict.
        if (room().toLong() < ONE_CHUNK_ROOM) {
            stop(PendantSyncStopReason.QueueFull)
            return
        }
        // Every file is its own run: a chunk's frames are laid end to end, and two files are never
        // contiguous audio.
        closeOpenChunk()
        current = file
        currentIndex = index
        durableBytes = cursor?.bytes ?: 0L
        durableFrames = cursor?.frames ?: 0
        receivedBytes = durableBytes
        pendingBlocks = 0
        pendingFrames = 0
        buffer = ByteArray(0)
        transferOpen = true
        phase = PendantSyncPhase.Reading
        send(OmiFileStorage.readCommand(index, durableBytes))
    }

    private fun handleWhileReading(value: ByteArray) {
        if (value.size == 1) {
            when (val status = OmiBytes.u8(value, 0)) {
                // The READ was accepted (storage.c:437-438); the data follows.
                OmiFileStorage.STATUS_OK -> Unit
                OmiFileStorage.STATUS_FILE_DONE -> fileFinished()
                // An aborted transfer reports why (storage.c:700-709).
                else -> stop(PendantSyncStopReason.Pendant(status))
            }
            return
        }
        val file = current
        if (value.size <= 4 || file == null) {
            stop(PendantSyncStopReason.Dialect)
            return
        }
        // Every data notification repeats the file's own stamp (storage.c:523-531, 560-569). One
        // that is not this file's means we are receiving an older transfer's tail.
        val stamp = OmiBytes.be32(value, 0)
        if (stamp != file.timestamp) {
            stop(PendantSyncStopReason.Inconsistent)
            return
        }
        take(value.copyOfRange(4, value.size), file)
    }

    private fun take(bytes: ByteArray, file: OmiStoredFile) {
        receivedBytes = (receivedBytes + bytes.size) and 0xFFFF_FFFFL
        buffer += bytes
        while (buffer.size >= OmiFileStorage.BLOCK_BYTES) {
            val block = buffer.copyOfRange(0, OmiFileStorage.BLOCK_BYTES)
            buffer = buffer.copyOfRange(OmiFileStorage.BLOCK_BYTES, buffer.size)
            val frames = OmiStorage.frames(block)
            recordsDone += 1
            pendingBlocks += 1
            if (frames.isEmpty()) continue
            if (openFrames.isEmpty()) {
                openStart = placement.start(
                    file = file,
                    framesBefore = durableFrames + pendingFrames,
                    blocks = 1,
                    now = now(),
                    pendingSeconds = pendingSeconds,
                )
            }
            openFrames.addAll(frames)
            pendingFrames += frames.size
            secondsSynced += frames.size.toDouble() * OmiStorage.FRAME_SECONDS
            if (openFrames.size >= MAX_FRAMES_PER_CHUNK && !commit()) return
        }
    }

    /**
     * Writes what is in hand durably and advances the cursor behind it. False when the write
     * failed or the store filled up (the machine has already stopped).
     */
    private fun commit(): Boolean {
        closeOpenChunk()
        if (ready.isEmpty()) return true
        val chunks: List<ChunkCutter.Chunk> = ready
        ready = ArrayList()
        if (!persist(chunks)) {
            stop(PendantSyncStopReason.PersistFailed, persisted = true)
            return false
        }
        // Only now — the cursor is a promise that these bytes are on disk.
        advanceDurable()
        // Reading on with no room left would evict the backlog we just wrote, and the pendant is
        // the safer place for what is left.
        if (room().toLong() < ONE_CHUNK_ROOM) {
            stop(PendantSyncStopReason.QueueFull, persisted = true)
            return false
        }
        return true
    }

    /** What was in hand is now on disk: move the resume point, and remember it unless the file has no usable name. */
    private fun advanceDurable() {
        durableBytes += pendingBlocks.toLong() * OmiFileStorage.BLOCK_BYTES
        durableFrames += pendingFrames
        val file = current
        if (file != null && file.timestamp != 0L) {
            cursors.setCursor(file.timestamp, durableBytes, durableFrames)
        }
        pendingBlocks = 0
        pendingFrames = 0
    }

    private fun closeOpenChunk() {
        if (openFrames.isEmpty()) return
        ready.add(ChunkCutter.Chunk(openStart, openFrames))
        openFrames = ArrayList()
    }

    /** The firmware pushed the whole file — and deleted it, unless it is the one it is recording into (storage.c:712-732). */
    private fun fileFinished() {
        transferOpen = false
        val file = current
        if (file == null) {
            stop(PendantSyncStopReason.Inconsistent)
            return
        }
        // A trailing partial block is the file's own tail; parse it, since nothing will send it
        // again.
        if (buffer.isNotEmpty()) {
            val frames = OmiStorage.frames(buffer)
            buffer = ByteArray(0)
            if (frames.isNotEmpty()) {
                if (openFrames.isEmpty()) {
                    openStart = placement.start(
                        file = file,
                        framesBefore = durableFrames + pendingFrames,
                        blocks = 1,
                        now = now(),
                        pendingSeconds = pendingSeconds,
                    )
                }
                openFrames.addAll(frames)
                pendingFrames += frames.size
                secondsSynced += frames.size.toDouble() * OmiStorage.FRAME_SECONDS
            }
        }
        closeOpenChunk()
        val chunks: List<ChunkCutter.Chunk> = ready
        ready = ArrayList()
        if (chunks.isNotEmpty() && !persist(chunks)) {
            stop(PendantSyncStopReason.PersistFailed, persisted = true)
            return
        }
        // The file is gone from the pendant (or kept only as the live recording), so its cursor
        // has nothing left to point at.
        cursors.forgetCursor(file.timestamp)
        finishedButKept.add(file.timestamp)
        current = null
        pendingBlocks = 0
        pendingFrames = 0
        // Its deletion moved every index after it: ask for a fresh listing rather than guess.
        listings = maxOf(0, listings - 1)
        phase = PendantSyncPhase.AskingInfo
        awaitingStopAck = false
        send(OmiFileStorage.listCommand())
    }

    // -- Ending -------------------------------------------------------------------------------

    private fun stop(reason: PendantSyncStopReason, persisted: Boolean = false) {
        if (transferOpen) {
            // Stop the stream: a transfer the firmware finishes is a file it deletes, and nobody
            // is receiving this one any more.
            send(OmiFileStorage.stopCommand())
            transferOpen = false
        }
        if (!persisted) {
            closeOpenChunk()
            if (ready.isNotEmpty()) {
                val chunks: List<ChunkCutter.Chunk> = ready
                ready = ArrayList()
                if (persist(chunks)) {
                    advanceDurable()
                } else {
                    log("file sync: persist failed while stopping (${reason::class.simpleName})")
                }
                pendingBlocks = 0
                pendingFrames = 0
            }
        }
        phase = PendantSyncPhase.Stopped(reason)
    }

    private fun touch() {
        lastActivity = now()
    }

    companion object {
        /** The bound on how early this dialect can place audio ([OmiFileStorage.ROTATION_SECONDS]), for the screen and the log. */
        const val PLACEMENT_WINDOW = OmiFileStorage.ROTATION_SECONDS

        /**
         * Listings in a row that moved nothing, before giving up — the guard against a pendant
         * whose listing and reads disagree forever (the ring path's `MAX_REASKS`).
         */
        private const val MAX_LISTINGS = 4

        /** Frames per chunk — the live bridge's size (~30 s), and the most audio that can be in hand when something goes wrong. */
        private const val MAX_FRAMES_PER_CHUNK = 1500

        /** One chunk's worth of store room: 1500 frames ≈ 300 blocks. */
        private const val ONE_CHUNK_ROOM = (MAX_FRAMES_PER_CHUNK / 5 * OmiStorage.QUEUE_BYTES_PER_RECORD).toLong()
    }
}
