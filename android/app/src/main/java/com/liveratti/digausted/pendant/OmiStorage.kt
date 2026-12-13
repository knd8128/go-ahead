package com.liveratti.digausted.pendant

import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor

// The pendant's offline buffer: what the Omi recorded while the phone was away, and how it is
// brought home (the stock app's "Offline Sync").
//
// Every byte layout below is read from the vendor firmware source at fw 3.0.21 (Omi CV1) and
// cross-checked against the vendor app's own parser. Paths are relative to
// github.com/BasedHardware/omi:
//
//   FW  = omi/firmware/omi/src
//   APP = app/lib/services
//
// What the firmware does, in short (FW/lib/core/transport.c:1215-1240): while NO phone is
// connected, each 20 ms Opus frame is packed into a 440-byte buffer and every full buffer becomes
// one ring RECORD on the SD NAND, stamped with the pendant's RTC; while a phone IS connected,
// frames go out live and nothing is stored. A phone drains the ring over the storage service.
//
// ⚠️ The one fact that shapes the whole design (FW/lib/core/storage.c:130-137, 407-434, 598-599,
// 766-779): fw 3.0.21 frees ring space ON ITS OWN as the BLE stack reports each DATA notification
// sent — every ~2 s mid-transfer, at DONE, and on disconnect. There is no app-level ack to
// withhold. So the invariant "never let the pendant forget audio that is not yet on the phone's
// disk" cannot be enforced by the phone on this firmware; it can only be BOUNDED. The bound used
// here: read in windows of [OmiStorage.WINDOW_RECORDS] (~30 s of audio), write each window
// durably (fsync) before asking for the next, and never ask for a window the store has no room to
// keep. Worst case on fw 3.0.21: one window, if the app dies between the radio delivering it and
// the fsync (a second or two).
//
// fw 3.0.21 frees only what the BLE stack had confirmed when it sent DONE (storage.c:773-778 →
// 414-434), and up to CONFIG_BT_CONN_TX_MAX-2 DATA notifications are still in flight then: their
// completions land after `reset_transfer_state` zeroed the counter, so a few records behind DONE's
// `next_seq` stay on the pendant. The next window's checkpoint frees them; after the LAST window
// nothing would, and the next connect would read them again and store them twice. So on legacy
// firmware, after each DONE whose records are durable, one anonymous ADVANCE(next_seq) closes that
// gap — what the vendor app does (APP/wals/ring_storage_sync.dart:39-41, 925-933), and what
// custody §1c allows within the same connection. It is never sent for records that are not on the
// phone's disk, and never across links.
//
// The vendor's custody contract v1 (APP/wals/PENDANT_RING_CUSTODY.md) is the firmware change that
// removes that window — `CAP_APP_ACK_RECLAIM`: the pendant frees ONLY on an explicit, ring-scoped
// ADVANCE. It is honoured here when INFO advertises it ([OmiRingInfo.custody]): ADVANCE_ID is sent
// only after `persist` returned true. No firmware in the vendor tree at 3.0.21 advertises it, so
// that path is written from the contract and has never run against hardware.
//
// Numeric types: protocol u64 values (sequence numbers, ring id) are ULong, u32 values are Long
// (so they never go negative), u16/u8 values are Int. Times are epoch seconds as Double.

/** Big/little-endian helpers over [ByteArray]; every read masks the sign away. */
internal object OmiBytes {
    fun u8(b: ByteArray, at: Int): Int = b[at].toInt() and 0xFF

    fun be16(b: ByteArray, at: Int): Int = (u8(b, at) shl 8) or u8(b, at + 1)

    fun be32(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0 until 4) v = (v shl 8) or u8(b, at + i).toLong()
        return v
    }

    fun be64(b: ByteArray, at: Int): ULong {
        var v = 0uL
        for (i in 0 until 8) v = (v shl 8) or u8(b, at + i).toULong()
        return v
    }

    fun le32(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0 until 4) v = v or (u8(b, at + i).toLong() shl (8 * i))
        return v
    }

    fun be32Bytes(v: Long): ByteArray =
        ByteArray(4) { ((v shr (8 * (3 - it))) and 0xFF).toByte() }

    fun le32Bytes(v: Long): ByteArray =
        ByteArray(4) { ((v shr (8 * it)) and 0xFF).toByte() }

    fun be64Bytes(v: ULong): ByteArray =
        ByteArray(8) { ((v shr (8 * (7 - it))) and 0xFFuL).toByte() }

    /** A u64 counted record number as a non-negative [Long] (saturating). */
    fun ULong.toLongClamped(): Long = if (this > Long.MAX_VALUE.toULong()) Long.MAX_VALUE else toLong()
}

/** The storage-protocol constants, each with the line it was read from. */
object OmiStorage {
    /**
     * FW/lib/core/storage.c:69-74 (`BT_UUID_128_ENCODE(0x30295780, 0x4301, 0xEABD, 0x2904,
     * 0x2849ADFEAE43)` and siblings).
     */
    val SERVICE: UUID = UUID.fromString("30295780-4301-EABD-2904-2849ADFEAE43")

    /**
     * WRITE + NOTIFY: commands go in, every protocol notification comes out (storage.c:81-87).
     * WRITE only — no write-without-response.
     */
    val CONTROL: UUID = UUID.fromString("30295781-4301-EABD-2904-2849ADFEAE43")

    /** READ: a 16-byte status snapshot (storage.c:88-93, 605-619). */
    val STATUS: UUID = UUID.fromString("30295782-4301-EABD-2904-2849ADFEAE43")

    /**
     * The time-sync service: the pendant stores NOTHING offline while its RTC is unset
     * (FW/sd_card.c:680-687 returns before writing), and the phone is what sets it
     * (FW/lib/core/transport.c:226-264).
     */
    val TIME_SERVICE: UUID = UUID.fromString("19B10030-E8F2-537E-4F6C-D104768A1214")

    /** WRITE: 4 bytes, see [timeSyncValue]. */
    val TIME_WRITE: UUID = UUID.fromString("19B10031-E8F2-537E-4F6C-D104768A1214")

    /**
     * READ: the pendant's clock now, 4 bytes, native `uint32_t` epoch seconds; 0 while its RTC is
     * unset (transport.c:226-230, 263-268). Read BEFORE the write above, it is how far the
     * pendant's clock was off — the one number that can put a stale-clock run back in place (see
     * [OmiOfflineTimeline]).
     */
    val TIME_READ: UUID = UUID.fromString("19B10032-E8F2-537E-4F6C-D104768A1214")

    /**
     * One ring record: a 4-byte big-endian UTC-seconds stamp + 440 bytes of packed Opus
     * (FW/lib/core/sd_card.h:9-12, sd_card.c:698-699).
     */
    const val RECORD_BYTES = 444
    const val TIMESTAMP_BYTES = 4
    const val PAYLOAD_BYTES = 440

    // Commands (storage.c:22-26; custody v1: PENDANT_RING_CUSTODY.md §1c).
    internal const val CMD_STOP = 0x03
    internal const val CMD_INFO = 0x10
    internal const val CMD_READ = 0x11

    /**
     * Anonymous ADVANCE `[0x12][seq u64 BE]` (storage.c:646-652). Legacy firmware only, only after
     * DONE, only for records already durable on the phone, only on the link that read them (see
     * the header). ⚠️ On the FILE dialect the same byte is DELETE_FILE: see [OmiStorageDialect].
     */
    internal const val CMD_ADVANCE = 0x12
    internal const val CMD_ADVANCE_ID = 0x15
    // ⚠️ 0x13 (CLEAR) is deliberately absent: nothing here may erase the pendant's audio.

    // Notifications (storage.c:34-38).
    internal const val NOTIFY_ACK = 0x01
    internal const val NOTIFY_INFO = 0x02
    internal const val NOTIFY_DATA = 0x03
    internal const val NOTIFY_DONE = 0x04
    internal const val NOTIFY_READ_BEGIN = 0x05

    /** Ack / DONE statuses (storage.c:30-32; custody §1c adds 11). */
    const val STATUS_OK = 0
    const val STATUS_INVALID_COMMAND = 6
    const val STATUS_NOT_READY = 9
    const val STATUS_SEQ_OUT_OF_RANGE = 10
    const val STATUS_RING_ID_MISMATCH = 11

    /** Custody capability bits (PENDANT_RING_CUSTODY.md §1, §1c). */
    internal const val CAP_APP_ACK_RECLAIM = 0x01
    internal const val CAP_RING_ID = 0x08

    /**
     * One stored frame is 20 ms: the same encoder feeds the ring and the live stream
     * (transport.c:1142 copies `tx_buffer`, config.h:29-36: 320 samples at 16 kHz, `CODEC_ID 21`).
     */
    const val FRAME_SECONDS: Double = Omi.FRAME_SECONDS

    /**
     * Approximate seconds one record holds, for "how much is waiting" BEFORE a sync counts real
     * frames: 32 kbps (config.h:33) is 80 B per 20 ms frame, 81 with its length byte, so 440 B
     * holds 5 frames = 0.1 s. VBR frames shrink in silence, so the real figure is this or more.
     */
    const val ESTIMATED_SECONDS_PER_RECORD = 0.1

    /**
     * Records per READ. ~30 s of audio, ~133 KB on the wire: the most that can be lost on fw
     * 3.0.21 if the app dies mid-window (see above).
     */
    const val WINDOW_RECORDS = 300

    /**
     * Store bytes one record costs (4/3 of 440 for base64'd JSON plus quoting, rounded up) — the
     * room check before each window. The bridge's `room()` must be in the same unit.
     */
    const val QUEUE_BYTES_PER_RECORD = 640

    /** CMD_RING_INFO. */
    internal fun infoCommand(): ByteArray = byteArrayOf(CMD_INFO.toByte())

    /**
     * The 440-byte block packing, which is **the same in both dialects**: `write_to_storage`
     * (transport.c:1134-1167) is one function, and the ring puts a stamp in front of its blocks
     * while the file dialect concatenates them bare ([OmiFileStorage]). Documented on
     * [OmiRingRecord.frames], forwarded here so the file dialect does not have to speak through a
     * ring type.
     */
    internal fun frames(block: ByteArray): List<ByteArray> = OmiRingRecord.frames(block)

    /** CMD_RING_READ `[0x11][start u64 BE][count u32 BE]` (storage.c:635-643: 9 or 13 bytes; count 0 = everything). */
    internal fun readCommand(start: ULong, count: Long): ByteArray =
        byteArrayOf(CMD_READ.toByte()) + OmiBytes.be64Bytes(start) + OmiBytes.be32Bytes(count)

    /** CMD_STOP_SYNC (storage.c:661-664). */
    internal fun stopCommand(): ByteArray = byteArrayOf(CMD_STOP.toByte())

    /** CMD_RING_ADVANCE `[0x12][seq u64 BE]`, 9 bytes (storage.c:646-652). */
    internal fun advanceCommand(seq: ULong): ByteArray =
        byteArrayOf(CMD_ADVANCE.toByte()) + OmiBytes.be64Bytes(seq)

    /** CMD_RING_ADVANCE_ID `[0x15][ring_id u64 BE][seq u64 BE]`, custody v1 only (PENDANT_RING_CUSTODY.md §1c). */
    internal fun advanceIdCommand(ringId: ULong, seq: ULong): ByteArray =
        byteArrayOf(CMD_ADVANCE_ID.toByte()) + OmiBytes.be64Bytes(ringId) + OmiBytes.be64Bytes(seq)

    /**
     * The time-sync write (characteristic [TIME_WRITE]): 4 bytes, `memcpy`'d into a `uint32_t`
     * on a little-endian nRF5340 (transport.c:244-252), so little-endian — the vendor app writes
     * `setUint32(0, epoch, Endian.little)` (APP/devices/connectors/omi_connection.dart:315-316).
     */
    fun timeSyncValue(epoch: Double): ByteArray {
        val seconds = floor(epoch).toLong().coerceIn(0L, 0xFFFF_FFFFL)
        return OmiBytes.le32Bytes(seconds)
    }

    /**
     * How far the pendant's clock may drift before it is worth rewriting.
     *
     * The vendor app sets the clock on every connect. Each write is an NVS write on a unit whose
     * predecessor died, and a foreground refresh can reconnect several times an hour, so a clock
     * that is already right is not rewritten. ⚠️ Two seconds, not something smaller: one stamp
     * dates a whole 30-minute file on fw 3.0.19, so a second either way changes nothing we can
     * even measure.
     */
    const val CLOCK_DRIFT_TOLERANCE_S = 2.0

    /**
     * Whether the clock has to be written: when the pendant did not say what time it thinks it is
     * (an unset RTC records NOTHING offline, sd_card.c:680), or when it is off by more than the
     * tolerance. Pure, so "we stopped writing it when it was right" is a test and not a claim
     * about the radio.
     */
    fun needsClockWrite(deviceTime: Long?, now: Double, tolerance: Double = CLOCK_DRIFT_TOLERANCE_S): Boolean {
        if (deviceTime == null) return true
        return abs(now - deviceTime.toDouble()) > tolerance
    }

    /**
     * The time read ([TIME_READ]): the same little-endian `uint32_t` (`bt_gatt_attr_read` of a
     * native value). Null when short, or 0 — the pendant's "my RTC is unset", which says nothing
     * about an offset.
     */
    fun deviceTime(value: ByteArray): Long? {
        if (value.size < 4) return null
        val seconds = OmiBytes.le32(value, 0)
        return if (seconds == 0L) null else seconds
    }
}

/**
 * The 16-byte status read: four native (little-endian) `uint32_t`s (storage.c:611-618; the vendor
 * app reads them `Endian.little`, APP/devices/ring_protocol.dart:70-78).
 */
data class OmiStorageStatus(
    val usedBytes: Long,
    val unreadRecords: Long,
    val freeBytes: Long,
    /** The pendant's RTC holds a real time. While it does not, it records nothing offline (FW/sd_card.c:680). */
    val rtcValid: Boolean,
) {
    companion object {
        fun parse(data: ByteArray): OmiStorageStatus? {
            if (data.size < 16) return null
            return OmiStorageStatus(
                usedBytes = OmiBytes.le32(data, 0),
                unreadRecords = OmiBytes.le32(data, 4),
                freeBytes = OmiBytes.le32(data, 8),
                rtcValid = OmiBytes.le32(data, 12) != 0L,
            )
        }
    }
}

/**
 * NOTIFY_INFO: `[0x02][read u64][write u64][capacity u32][dropped u64][record_size u16]`
 * big-endian, 31 bytes (storage.c:361-367); custody v1 firmware appends caps u8, contract version
 * u8 and ring_id u64 (PENDANT_RING_CUSTODY.md §1c, 41 bytes).
 */
data class OmiRingInfo(
    val readSeq: ULong,
    val writeSeq: ULong,
    val capacityRecords: Long,
    /** Records the ring overwrote because it was full — cumulative, never recovered (sd_card.c:523-527). */
    val droppedRecords: ULong,
    val recordSize: Int,
    val caps: Int,
    val contractVersion: Int,
    val ringId: ULong?,
) {
    val unreadRecords: ULong get() = if (writeSeq >= readSeq) writeSeq - readSeq else 0uL

    /**
     * The pendant waits for a ring-scoped ADVANCE before freeing anything: app-ack reclaim AND
     * ring id, contract v1+, and a ring id to scope by.
     */
    val custody: Boolean
        get() = caps and OmiStorage.CAP_APP_ACK_RECLAIM != 0 &&
            caps and OmiStorage.CAP_RING_ID != 0 &&
            contractVersion >= 1 && ringId != null

    companion object {
        fun parse(data: ByteArray): OmiRingInfo? {
            if (data.size < 31 || OmiBytes.u8(data, 0) != OmiStorage.NOTIFY_INFO) return null
            return OmiRingInfo(
                readSeq = OmiBytes.be64(data, 1),
                writeSeq = OmiBytes.be64(data, 9),
                capacityRecords = OmiBytes.be32(data, 17),
                droppedRecords = OmiBytes.be64(data, 21),
                recordSize = OmiBytes.be16(data, 29),
                caps = if (data.size >= 32) OmiBytes.u8(data, 31) else 0,
                contractVersion = if (data.size >= 33) OmiBytes.u8(data, 32) else 0,
                ringId = if (data.size >= 41) OmiBytes.be64(data, 33) else null,
            )
        }
    }
}

/** One notification on the control characteristic, decoded. */
internal sealed class OmiStorageNotification {
    /** `[0x01][status]` (storage.c:336-341). */
    data class Ack(val status: Int) : OmiStorageNotification()

    data class Info(val info: OmiRingInfo) : OmiStorageNotification()

    /** `[0x03][bytes…]` — raw ring bytes NOT aligned to records (storage.c:568-572: chunks of MTU-4). */
    class Data(val bytes: ByteArray) : OmiStorageNotification()

    /** `[0x04][status][next_seq u64 BE]` (storage.c:343-349). */
    data class Done(val status: Int, val nextSeq: ULong) : OmiStorageNotification()

    /** `[0x05][start u64 BE][count u32 BE]` (storage.c:502-507). */
    data class ReadBegin(val start: ULong, val count: Long) : OmiStorageNotification()

    /** Anything else, or a known opcode cut short. */
    data class Other(val opcode: Int) : OmiStorageNotification()

    companion object {
        fun parse(value: ByteArray): OmiStorageNotification {
            if (value.isEmpty()) return Other(0)
            val opcode = OmiBytes.u8(value, 0)
            return when {
                opcode == OmiStorage.NOTIFY_ACK && value.size >= 2 -> Ack(OmiBytes.u8(value, 1))
                opcode == OmiStorage.NOTIFY_INFO ->
                    OmiRingInfo.parse(value)?.let { Info(it) } ?: Other(opcode)
                opcode == OmiStorage.NOTIFY_DATA -> Data(value.copyOfRange(1, value.size))
                opcode == OmiStorage.NOTIFY_DONE && value.size >= 10 ->
                    Done(OmiBytes.u8(value, 1), OmiBytes.be64(value, 2))
                opcode == OmiStorage.NOTIFY_READ_BEGIN && value.size >= 13 ->
                    ReadBegin(OmiBytes.be64(value, 1), OmiBytes.be32(value, 9))
                else -> Other(opcode)
            }
        }
    }
}

/** One ring record, parsed. */
class OmiRingRecord(
    /**
     * UTC seconds when the pendant committed the record — stamped in the SD worker as the FULL
     * 440-byte buffer arrived (sd_card.c:684, 698), so it is the time of the record's LAST
     * frame, truncated to the second. Null when the record carries no usable time.
     */
    val timestamp: Long?,
    /** One Opus frame per element. */
    val frames: List<ByteArray>,
) {
    companion object {
        /**
         * Bit 31 of a stamp means "seconds since boot, RTC unset" on custody v1 firmware
         * (PENDANT_RING_CUSTODY.md §5); fw 3.0.21 never sets it — it does not record at all
         * without a valid RTC (sd_card.c:680-687).
         */
        const val UPTIME_FLAG = 0x8000_0000L

        /** Null unless [record] is exactly [OmiStorage.RECORD_BYTES] long. */
        fun parse(record: ByteArray): OmiRingRecord? {
            if (record.size != OmiStorage.RECORD_BYTES) return null
            val raw = OmiBytes.be32(record, 0)
            val stamp = if (raw == 0L || raw and UPTIME_FLAG != 0L) null else raw
            return OmiRingRecord(stamp, frames(record.copyOfRange(OmiStorage.TIMESTAMP_BYTES, record.size)))
        }

        /**
         * The 440-byte payload is `[len u8][frame len bytes]…` as `write_to_storage` packs it
         * (transport.c:1140-1170), and the parse is the vendor app's
         * (APP/devices/ring_protocol.dart:185-201):
         *
         * - a 0 byte is skipped (the static buffer starts zeroed);
         * - `offset + 1 + len >= 440` ends the record. When the next frame does not fit, the
         *   firmware writes its length byte at the current offset WITHOUT the frame
         *   (transport.c:1149) and the frame opens the next record, so everything after that
         *   byte is stale from an older fill. A real frame always ends by index 438 (the fit test
         *   is against `MAX_WRITE_SIZE - 1`), which is why the comparison is `>=`.
         */
        fun frames(payload: ByteArray): List<ByteArray> {
            val frames = ArrayList<ByteArray>()
            var offset = 0
            while (offset < payload.size - 1) {
                val size = OmiBytes.u8(payload, offset)
                if (size == 0) {
                    offset += 1
                    continue
                }
                if (offset + 1 + size >= payload.size) break
                frames.add(payload.copyOfRange(offset + 1, offset + 1 + size))
                offset += size + 1
            }
            return frames
        }
    }
}

/**
 * DATA notifications carry ring bytes cut at the MTU, not at records (storage.c:568): this
 * rebuilds 444-byte records across them.
 *
 * ⚠️⚠️ **It never cuts blind.** The cut used to be every 444 bytes with no check, so ONE
 * notification lost on a failing link shifted every later cut into the middle of the audio: the 4
 * "stamp" bytes were Opus, and hundreds of pieces of a day were filed between 1970 and 2038. On
 * fw 3.0.21 the pendant frees what it streams, so a misaligned record is audio lost for good —
 * unless the cut finds its way back.
 *
 * How a record is recognised, three checks:
 *
 * 1. **Its frames.** Every frame the pendant's encoder emits opens with the SAME Opus TOC byte
 *    (measured: 197 049 of 197 049 packets were `0xB8`, 60–169 B, so a full record holds ≥ 2
 *    frames); misaligned bytes give a random first byte per "frame". The TOC is not hard-coded:
 *    the window's first record is aligned by construction (READ_BEGIN resets the cut) and pins
 *    it, so another encoder config still works. Until one is pinned, cuts are accepted as before.
 * 2. **Its stamp follows the last one** (−2 s … +10 s). The frame check alone is fooled by a cut
 *    that lands 4 bytes before a real frame, and then the "stamp" is Opus — exactly the 1970 dates.
 * 3. **When 2 fails**, the cut first looks for the offset whose stamp DOES follow the last one (a
 *    lost notification); only if there is none is it a jump. A real jump (the mic slept, the clock
 *    was restored) is accepted only if the record after it passes 1 AND its stamp follows this
 *    one; otherwise the cut slides byte by byte to the next offset where a record and its
 *    successor agree. Two random stamps 0–10 s apart do not happen. What it slid over is counted
 *    in [skippedBytes]; at the end of a window ([finish]), where no successor can come, check 1
 *    alone decides.
 */
internal class OmiRecordReassembler {
    private var buffer = ByteArray(0)

    /** The Opus TOC byte this window's frames open with, pinned by its first record. */
    var toc: Int? = null
        private set

    /** Bytes thrown away to get back onto a record boundary. */
    var skippedBytes = 0
        private set
    private var lastStamp: Long? = null

    val pendingBytes: Int get() = buffer.size

    fun append(bytes: ByteArray): List<ByteArray> {
        buffer += bytes
        return drain(final = false)
    }

    /** The window's DONE arrived: nothing more will follow these bytes. */
    fun finish(): List<ByteArray> = drain(final = true)

    private fun drain(final: Boolean): List<ByteArray> {
        val size = OmiStorage.RECORD_BYTES
        val records = ArrayList<ByteArray>()
        while (buffer.size >= size) {
            val bytes = buffer
            val pinned = toc
            if (pinned == null) {
                // Only the window's very first cut is aligned by construction; once anything was
                // skipped, position 0 proves nothing.
                if (skippedBytes == 0) {
                    val first = sharedToc(bytes, 0)
                    if (first != null) {
                        toc = first
                        take(bytes, 0, records)
                        continue
                    }
                }
                // The window's first record is already broken (a loss inside it): learn the TOC
                // from two consecutive records that agree. From 0: after a trim, position 0 is
                // the first byte never checked, and a boundary that lands there must not be lost.
                var offset = 0
                var learnedAt = -1
                var learnedToc = 0
                var undecided = false
                while (offset + size <= bytes.size) {
                    val tocHere = sharedToc(bytes, offset)
                    if (tocHere != null) {
                        if (offset + 2 * size <= bytes.size) {
                            if (sharedToc(bytes, offset + size) == tocHere && continuesStamped(bytes, offset)) {
                                learnedAt = offset
                                learnedToc = tocHere
                                break
                            }
                        } else {
                            undecided = !final
                            break
                        }
                    }
                    offset += 1
                }
                if (learnedAt >= 0) {
                    toc = learnedToc
                    skippedBytes += learnedAt
                    take(bytes, learnedAt, records)
                    continue
                }
                if (undecided) {
                    skippedBytes += offset
                    buffer = bytes.copyOfRange(offset, bytes.size)
                    break
                }
                if (final) {
                    // No two records agree and nothing more is coming: what the old cut would
                    // have done, so never worse than it.
                    take(bytes, 0, records)
                    continue
                }
                val drop = bytes.size - (size - 1)
                skippedBytes += drop
                buffer = bytes.copyOfRange(drop, bytes.size)
                break
            }
            if (isRecord(bytes, 0, pinned) && follows(bytes, 0, lastStamp)) {
                take(bytes, 0, records)
                continue
            }
            // Off the boundary, or a jump. First: an offset that continues the last real stamp (a
            // cut shifted by a byte or two is fooled by a successor shifted the same way, never
            // by this).
            if (lastStamp != null) {
                var offset = 0
                var resumed = -1
                while (offset + size <= bytes.size) {
                    if (isRecord(bytes, offset, pinned) &&
                        rawStamp(bytes, offset) != 0L &&
                        follows(bytes, offset, lastStamp)
                    ) {
                        resumed = offset
                        break
                    }
                    offset += 1
                }
                if (resumed >= 0) {
                    skippedBytes += resumed
                    take(bytes, resumed, records)
                    continue
                }
            }
            // Then a jump: the first offset whose record and successor agree.
            var offset = 0
            var found = -1
            var undecided = false
            while (offset + size <= bytes.size) {
                if (isRecord(bytes, offset, pinned)) {
                    if (offset + 2 * size <= bytes.size) {
                        if (isRecord(bytes, offset + size, pinned) && continuesStamped(bytes, offset)) {
                            found = offset
                            break
                        }
                    } else if (final) {
                        found = offset
                        break
                    } else {
                        undecided = true
                        break
                    }
                }
                offset += 1
            }
            if (found >= 0) {
                skippedBytes += found
                take(bytes, found, records)
                continue
            }
            // Drop what is decided not to open a record; keep the rest.
            val drop = if (undecided) offset else bytes.size - (size - 1)
            skippedBytes += drop
            buffer = bytes.copyOfRange(drop, bytes.size)
            break
        }
        return records
    }

    private fun take(bytes: ByteArray, offset: Int, into: MutableList<ByteArray>) {
        val size = OmiStorage.RECORD_BYTES
        into.add(bytes.copyOfRange(offset, offset + size))
        stamp(bytes, offset)?.let { lastStamp = it }
        buffer = bytes.copyOfRange(offset + size, bytes.size)
    }

    companion object {
        const val BACK_TOLERANCE = 2L
        const val AHEAD_TOLERANCE = 10L

        /** The record's stamp when it carries a time (see [OmiRingRecord]). */
        fun stamp(bytes: ByteArray, offset: Int): Long? {
            val raw = rawStamp(bytes, offset)
            return if (raw == 0L || raw and OmiRingRecord.UPTIME_FLAG != 0L) null else raw
        }

        /** A jump candidate: its own word is a real time and its successor's real time follows it. */
        fun continuesStamped(bytes: ByteArray, offset: Int): Boolean {
            val raw = rawStamp(bytes, offset)
            // An unstamped word cannot vouch for a jump: half of all random words look like one.
            // Without a time, only check 1 is left, and that is the window's first record or
            // `finish`.
            if (raw == 0L || raw and OmiRingRecord.UPTIME_FLAG != 0L) return false
            val next = offset + OmiStorage.RECORD_BYTES
            if (rawStamp(bytes, next) == 0L) return false
            return follows(bytes, next, raw)
        }

        /** The never-filled record: every byte zero. */
        fun isNeverFilled(bytes: ByteArray, offset: Int): Boolean {
            for (i in offset until offset + OmiStorage.RECORD_BYTES) if (bytes[i].toInt() != 0) return false
            return true
        }

        /** The raw stamp word, as the pendant wrote it. */
        fun rawStamp(bytes: ByteArray, offset: Int): Long = OmiBytes.be32(bytes, offset)

        /**
         * The record at [offset] continues a stamped stream at [previous].
         * ⚠️ A word with bit 31 set is "no time" to [OmiRingRecord], and half of all random words
         * have it: in a stream that IS stamped it is not a continuation, it is a misaligned cut.
         * Only an all-zero word (the never-filled record) continues anything.
         */
        fun follows(bytes: ByteArray, offset: Int, previous: Long?): Boolean {
            if (previous == null) return true
            val raw = rawStamp(bytes, offset)
            if (raw == 0L) return isNeverFilled(bytes, offset)
            if (raw and OmiRingRecord.UPTIME_FLAG != 0L) return false
            // u32 wrapping adds, as the firmware's counter would.
            return ((raw + BACK_TOLERANCE) and 0xFFFF_FFFFL) >= previous &&
                raw <= ((previous + AHEAD_TOLERANCE) and 0xFFFF_FFFFL)
        }

        /** The TOC every frame of a record shares, when it has ≥ 2 frames. */
        fun sharedToc(bytes: ByteArray, offset: Int): Int? =
            sharedToc(bytes.copyOfRange(offset, offset + OmiStorage.RECORD_BYTES))

        fun sharedToc(record: ByteArray): Int? {
            val frames = OmiRingRecord.frames(record.copyOfRange(OmiStorage.TIMESTAMP_BYTES, record.size))
            if (frames.size < 2) return null
            val first = frames[0].firstOrNull() ?: return null
            return if (frames.all { it.firstOrNull() == first }) first.toInt() and 0xFF else null
        }

        fun isRecord(record: ByteArray, toc: Int): Boolean = isRecord(record, 0, toc)

        /**
         * The frame walk of [OmiRingRecord.frames], on the record that starts at [start], failing
         * at the first frame with another TOC.
         */
        fun isRecord(bytes: ByteArray, start: Int, toc: Int): Boolean {
            val payloadStart = start + OmiStorage.TIMESTAMP_BYTES
            val end = start + OmiStorage.RECORD_BYTES
            if (end > bytes.size) return false
            var offset = payloadStart
            var frames = 0
            var zeros = 0
            while (offset < end - 1) {
                val size = OmiBytes.u8(bytes, offset)
                if (size == 0) {
                    zeros += 1
                    offset += 1
                    continue
                }
                if (offset + 1 + size >= end) break
                if (OmiBytes.u8(bytes, offset + 1) != toc) return false
                frames += 1
                offset += size + 1
            }
            if (frames >= 2) return true
            // A never-filled record: nothing but zeros (the static buffer).
            return frames == 0 && zeros >= OmiStorage.PAYLOAD_BYTES - 1
        }
    }
}

/**
 * Puts stored records back on the clock they were spoken on.
 *
 * What time a record gets, exactly: its stamp is the UTC second in which its LAST frame was
 * committed (see [OmiRingRecord.timestamp]), so its first frame is placed at
 * `stamp + 0.5 − frames × 20 ms` — the middle of the truncated second, minus the record's own
 * audio. Consecutive records then CONTINUE that run at exactly 20 ms per frame (one stream,
 * sample-accurate), and the run is re-anchored only when a record's own placement disagrees with
 * the run by more than [TOLERANCE]. That is how the pendant's pauses show up: its mic sleeps
 * after 10 s of silence (FW/mic.c:445-448, `CONFIG_OMI_VAD_HOLD_MS`) and stores nothing until it
 * hears sound again, so the stamps jump while the frames do not.
 *
 * Accuracy: ±0.5 s from the truncated stamp, plus whatever the pendant's RTC drifted since a
 * phone last set it (the bridge sets it on every connect) — WHEN the clock ran continuously since
 * then. A record with NO usable time continues the run it follows; if none precedes it, it is
 * anchored at `fallback` and counted in [estimatedRecords] — on fw 3.0.21 that never happens.
 *
 * ⚠️ A non-zero stamp is NOT always real UTC on fw 3.0.21. After a reboot that was not a graceful
 * power-off (battery run flat, watchdog, fault) the RTC is restored from the epoch the LAST phone
 * write persisted (FW/rtc.c:199-216) and marked valid, so recording goes on (sd_card.c:680)
 * stamped "last sync + uptime" — hours in the past. Two signs give such a run away, the vendor
 * app's and one of ours:
 *
 * - a BACKWARD step between consecutive records (the vendor's "clock run",
 *   APP/wals/ring_storage_sync.dart:57-72): 20 ms frames never outrun the clock, so a record
 *   placed before where the run already is was stamped by a clock that went back;
 * - a stamp before [notBefore]: the phone time through which an earlier link left the ring EMPTY.
 *   Nothing is stored while a phone is connected (transport.c:1215-1240), so real audio left on
 *   the ring after that is stamped after it.
 *
 * Such a run is untrusted for the rest of the sync (a forward jump inside it is a pause on the
 * same wrong clock). It is moved by [clockOffset] — the phone's clock minus the pendant's, read
 * before the bridge set it ([OmiStorage.TIME_READ]) — which is exact for the pendant's CURRENT
 * clock era and the best estimate there is for an older one; never past `latest`. Every record of
 * it is counted in [untrustedRecords].
 */
internal class OmiOfflineTimeline(
    val clockOffset: Double? = null,
    val notBefore: Double? = null,
) {
    data class Placement(val startedAt: Double, val newRun: Boolean)

    /** The run's first frame, by the PENDANT's clock. */
    private var anchor: Double? = null
    private var framesInRun = 0

    /** The run is on a clock that went wrong. */
    private var untrusted = false

    /** What the run is moved by (0 when trusted, or when moving it would put it in the future). */
    private var shift = 0.0
    var estimatedRecords = 0
        private set
    var untrustedRecords = 0
        private set

    /**
     * Where this record's first frame goes, and whether it starts a new run (no chunk may span a
     * run: a chunk's frames are laid end to end). [latest] is the phone's now: no placement may
     * land after it.
     */
    fun place(
        record: OmiRingRecord,
        latest: Double = Double.POSITIVE_INFINITY,
        fallback: () -> Double,
    ): Placement {
        val duration = record.frames.size.toDouble() * OmiStorage.FRAME_SECONDS
        var newRun = false
        val stamp = record.timestamp
        if (stamp != null) {
            val own = stamp.toDouble() + 0.5 - duration
            val current = anchor
            if (current != null) {
                val expected = current + framesInRun.toDouble() * OmiStorage.FRAME_SECONDS
                if (abs(own - expected) > TOLERANCE) {
                    if (own < expected) untrusted = true
                    begin(own, latest)
                    newRun = true
                }
            } else {
                val floor = notBefore
                if (floor != null && own < floor - NOT_BEFORE_SLACK) untrusted = true
                begin(own, latest)
                newRun = true
            }
            if (untrusted) untrustedRecords += 1
        } else if (anchor == null) {
            estimatedRecords += 1
            anchor = fallback()
            framesInRun = 0
            shift = 0.0
            newRun = true
        } else {
            estimatedRecords += 1
        }
        val start = (anchor ?: 0.0) + shift + framesInRun.toDouble() * OmiStorage.FRAME_SECONDS
        framesInRun += record.frames.size
        return Placement(start, newRun)
    }

    private fun begin(own: Double, latest: Double) {
        anchor = own
        framesInRun = 0
        shift = 0.0
        val offset = clockOffset
        if (untrusted && offset != null && own + offset <= latest) shift = offset
    }

    companion object {
        const val TOLERANCE = 2.0

        /**
         * How far before `notBefore` a stamp must fall to be called stale: the clock is set to
         * whole seconds and drifts, and `notBefore` is the phone's clock.
         */
        const val NOT_BEFORE_SLACK = 30.0
    }
}

/**
 * Which storage protocol the pendant in front of us speaks.
 *
 * ⚠️⚠️ The reason this type exists at all: **the two dialects use the same command bytes for
 * different things.** On the ring firmware `0x10` asks for the ring's INFO, `0x11` reads a record
 * range and `0x12` advances the read frontier; on the file firmware (`Omi_CV1_v3.0.19`,
 * `storage.c:30-35`) `0x10` lists files, `0x11` reads one file and **`0x12` DELETES a file by
 * index**. Our legacy ADVANCE is `[0x12][seq u64 BE]`, whose first argument byte would be read as
 * file index 0. So a wrong guess is not a failed sync, it is lost audio.
 *
 * How it chooses, and why the default leans the way it does:
 *
 * - `3.0.21` and newer → [RING]. That is the firmware the ring path was written and tested
 *   against, and the shape guards in [PendantOfflineSync] (INFO must be ≥ 31 bytes opening with
 *   `0x02`; a READ_BEGIN must match the window asked for) stop it before any ADVANCE if a future
 *   firmware answers differently.
 * - **anything else, including a version we cannot parse → [FILES].** Not because older is
 *   likelier, but because that dialect is the safe one to be wrong in: [PendantFileSync] only
 *   ever sends LIST, READ and STOP — never a byte that deletes anything in either dialect — and it
 *   refuses to read until a file listing parsed exactly ([OmiFileListing]). A pendant that answers
 *   something else ends the sync with [PendantSyncStopReason.Dialect] and keeps its audio.
 */
enum class OmiStorageDialect {
    /** Stamped 444-byte ring records (fw ≥ 3.0.21: `storage.c` `CMD_RING_*`). */
    RING,

    /** Timestamped files, oldest first (fw ≤ 3.0.20: `CMD_LIST_FILES`, `CMD_READ_FILE`). */
    FILES;

    companion object {
        /**
         * The dialect for a Device Information Service firmware revision (characteristic 0x2A26,
         * e.g. `"3.0.19"`). Never null: see the type's own note on why the fallback is [FILES].
         */
        fun forFirmware(revision: String?): OmiStorageDialect {
            val version = revision?.let { semantic(it) } ?: return FILES
            return if (compare(version, Triple(3, 0, 21)) >= 0) RING else FILES
        }

        /**
         * `"3.0.19"` → `(3, 0, 19)`; a build suffix (`"3.0.21-dirty"`) keeps its numbers, a
         * missing component reads as 0. Null when there is no leading number at all — which, by
         * this type's rule, means [FILES].
         */
        internal fun semantic(revision: String): Triple<Int, Int, Int>? {
            val parts = DIGITS.findAll(revision).take(3).mapNotNull { it.value.toIntOrNull() }.toList()
            val major = parts.firstOrNull() ?: return null
            return Triple(major, parts.getOrElse(1) { 0 }, parts.getOrElse(2) { 0 })
        }

        private val DIGITS = Regex("[0-9]+")

        private fun compare(a: Triple<Int, Int, Int>, b: Triple<Int, Int, Int>): Int {
            if (a.first != b.first) return a.first.compareTo(b.first)
            if (a.second != b.second) return a.second.compareTo(b.second)
            return a.third.compareTo(b.third)
        }
    }
}

/** Why a sync stopped: ONE vocabulary for both dialects. */
sealed class PendantSyncStopReason {
    object LinkDropped : PendantSyncStopReason()

    /** The pendant answered a status other than 0. */
    data class Pendant(val status: Int) : PendantSyncStopReason()

    /** What came back is not what was asked for. */
    object Inconsistent : PendantSyncStopReason()

    /** The store has no room for another window: reading it would only hand the pendant's audio to the disk cap to evict. */
    object QueueFull : PendantSyncStopReason()

    /** The store could not write the window to disk. */
    object PersistFailed : PendantSyncStopReason()

    object TimedOut : PendantSyncStopReason()

    /** The user paused: nothing is read from the pendant during a pause. */
    object Paused : PendantSyncStopReason()

    /**
     * The pendant answered the storage service in a dialect this app does not speak
     * ([OmiStorageDialect]): nothing further is sent, because the same byte means "give me the
     * next records" in one firmware and "delete file 0" in another. Its audio stays put.
     */
    object Dialect : PendantSyncStopReason()
}

/** Where a sync is, in the same vocabulary for both dialects. */
sealed class PendantSyncPhase {
    object Idle : PendantSyncPhase()
    object AskingInfo : PendantSyncPhase()
    object Reading : PendantSyncPhase()
    object Advancing : PendantSyncPhase()
    object Finished : PendantSyncPhase()
    data class Stopped(val reason: PendantSyncStopReason) : PendantSyncPhase()

    val isActive: Boolean
        get() = this === AskingInfo || this === Reading || this === Advancing
}

/**
 * What the bridge needs from an offline-sync engine, whichever dialect it speaks. Both
 * implementations are pure state machines with no Bluetooth in them, so both are driven by byte
 * fixtures in tests. Not thread-safe: confine to one thread (the bridge's).
 *
 * The unit of "records" is the same in both: one 440-byte block of packed Opus — a ring record's
 * payload, and 1/440 of a file. That is what keeps the progress bar,
 * [OmiStorage.ESTIMATED_SECONDS_PER_RECORD] and the diagnosis comparable across a firmware change.
 */
interface PendantSyncEngine {
    val phase: PendantSyncPhase

    /** 440-byte blocks the pendant held when this sync began. */
    val recordsAtStart: Long

    /** Blocks brought home so far (parsed, and persisted or in hand). */
    val recordsDone: Long

    /** Audio brought home this sync, counted in real frames. */
    val secondsSynced: Double

    /** Blocks placed on the clock by estimate because the pendant gave them no usable time. */
    val estimatedRecords: Int

    /** Blocks whose pendant stamp was written by a clock that had gone wrong. */
    val untrustedClockRecords: Int

    /** Audio the pendant lost for good because its storage filled up. Cumulative, as the pendant reports it; 0 when it cannot say. */
    val overwrittenRecords: Long

    /** 0…1 over what the pendant reported at the start. */
    val progress: Double?

    /** Bytes thrown away to get back onto a record boundary. */
    val skippedBytes: Int

    fun start()
    fun pause()
    fun handle(value: ByteArray)
    fun linkDropped()
    fun tick()
}

/**
 * The offline-sync state machine for the RING dialect, with no Bluetooth in it so it can be driven
 * by byte fixtures. Confined to one thread (the bridge's).
 *
 * The loop: STOP (ends a transfer a killed process may have left running) → INFO → READ one window
 * → (READ_BEGIN, DATA…, DONE) → persist the window DURABLY → ADVANCE (custody: ADVANCE_ID, legacy:
 * 0x12 for the in-flight tail; wait for its ack) → next window — until the ring is empty. Re-asks
 * INFO at the end, because the first READ makes the firmware flush its half-written batch
 * (sd_card.c:590-595), which can grow `write_seq` past the first snapshot.
 *
 * DATA and DONE count only after the READ_BEGIN that answers the READ in flight: anything before
 * it belongs to an older transfer.
 *
 * It never sends 0x13 (CLEAR). On anything unexpected — a status that is not 0, a READ_BEGIN or
 * DONE that disagrees with what was asked, a stall, a dropped link, the user's pause — it keeps
 * what it received (real audio, already freed by fw 3.0.21), sends STOP if a transfer may still be
 * running, and stops without advancing: what was not read stays on the pendant for the next
 * connect.
 *
 * @param send writes one command to the CONTROL characteristic ([OmiStorage.CONTROL], write with
 *   response).
 * @param persist writes chunks DURABLY (fsync) and returns true only once they are on disk.
 * @param room bytes the store can still take, in the unit of [OmiStorage.QUEUE_BYTES_PER_RECORD].
 * @param now the phone's clock, epoch seconds.
 * @param savedFrontier the last custody frontier [onAdvanced] reported, if any.
 * @param clockOffset phone clock minus pendant clock, read before the time write (see [OmiOfflineTimeline]).
 * @param notBefore the phone time through which an earlier link left the ring empty.
 * @param onAdvanced called after a custody ADVANCE was acked, so the frontier survives an app kill.
 */
class PendantOfflineSync(
    private val send: (ByteArray) -> Unit,
    private val persist: (List<ChunkCutter.Chunk>) -> Boolean,
    private val room: () -> Int,
    private val now: () -> Double = { System.currentTimeMillis() / 1000.0 },
    private val savedFrontier: Frontier? = null,
    clockOffset: Double? = null,
    notBefore: Double? = null,
    private val onAdvanced: (Frontier) -> Unit = {},
    private val log: (String) -> Unit = {},
) : PendantSyncEngine {

    /** Where the custody frontier is kept between connects (contract §1c: replay only within the SAME ring incarnation). */
    data class Frontier(val ringId: ULong, val seq: ULong)

    override var phase: PendantSyncPhase = PendantSyncPhase.Idle
        private set
    var lastInfo: OmiRingInfo? = null
        private set

    /** Records the pendant held when this sync began (first INFO). */
    override var recordsAtStart: Long = 0
        private set

    /** Records brought home so far (complete, parsed, persisted or in hand). */
    override var recordsDone: Long = 0
        private set

    /** Audio brought home this sync, counted in real frames. */
    override var secondsSynced: Double = 0.0
        private set

    /** Bytes thrown away this sync to get the cut back onto a record boundary after a lost notification (see [OmiRecordReassembler]). */
    override var skippedBytes: Int = 0
        private set
    override val estimatedRecords: Int get() = timeline.estimatedRecords

    /** Records stamped by a clock that went wrong (see [OmiOfflineTimeline]). */
    override val untrustedClockRecords: Int get() = timeline.untrustedRecords

    /** Records the ring overwrote because it was full, from its own INFO. */
    override val overwrittenRecords: Long
        get() = with(OmiBytes) { (lastInfo?.droppedRecords ?: 0uL).toLongClamped() }

    /** 0…1 over the records the pendant reported at the start. */
    override val progress: Double?
        get() = if (recordsAtStart > 0) minOf(1.0, recordsDone.toDouble() / recordsAtStart.toDouble()) else null

    private var reassembler = OmiRecordReassembler()
    private val timeline = OmiOfflineTimeline(clockOffset, notBefore)
    private var nextSeq: ULong? = null
    private var endSeq: ULong = 0uL
    private var windowStart: ULong = 0uL
    private var windowCount: Long = 0
    private var windowReceived: Long = 0
    private var beganOk = false
    private var transferOpen = false
    private var pendingAdvance: ULong? = null
    private var readAfterAdvance = false
    private var legacyAdvancing = false
    private var reasks = 0
    private var lastActivity = 0.0
    private var openStart = 0.0
    private var openFrames = ArrayList<ByteArray>()
    private var ready = ArrayList<ChunkCutter.Chunk>()

    // -- Events -------------------------------------------------------------------------------

    /**
     * Starts a sync: ends any transfer still running, then asks the pendant what it holds. The
     * STOP is for a READ an earlier process sent and died during (the link may outlive the
     * process, so the firmware keeps streaming): writes are ordered and the firmware consumes STOP
     * before it answers INFO (storage.c:691-707), so that transfer ends — unread, unfreed —
     * instead of streaming a window nobody keeps.
     */
    override fun start() {
        if (phase.isActive) return
        phase = PendantSyncPhase.AskingInfo
        touch()
        send(OmiStorage.stopCommand())
        send(OmiStorage.infoCommand())
    }

    /** The user paused: stop reading the pendant now, keep what is in hand. The owner starts a fresh sync on resume. */
    override fun pause() {
        if (!phase.isActive) return
        stop(PendantSyncStopReason.Paused)
    }

    /** One notification from the control characteristic. */
    override fun handle(value: ByteArray) {
        if (!phase.isActive) return
        touch()
        when (val note = OmiStorageNotification.parse(value)) {
            is OmiStorageNotification.Info -> takeInfo(note.info)
            is OmiStorageNotification.ReadBegin -> takeReadBegin(note.start, note.count)
            is OmiStorageNotification.Data -> takeData(note.bytes)
            is OmiStorageNotification.Done -> takeDone(note.status, note.nextSeq)
            is OmiStorageNotification.Ack -> takeAck(note.status)
            is OmiStorageNotification.Other -> Unit
        }
    }

    /** The link went away: the firmware already checkpointed what it sent (storage.c:766-771), so what arrived whole is kept. */
    override fun linkDropped() {
        if (!phase.isActive) return
        transferOpen = false
        stop(PendantSyncStopReason.LinkDropped)
    }

    /** Periodic: a sync that stopped hearing from the pendant gives up. */
    override fun tick() {
        if (!phase.isActive || now() - lastActivity < STALL_TIMEOUT) return
        stop(PendantSyncStopReason.TimedOut)
    }

    // -- Steps --------------------------------------------------------------------------------

    private fun takeInfo(info: OmiRingInfo) {
        if (phase != PendantSyncPhase.AskingInfo) return
        val first = lastInfo == null
        lastInfo = info
        endSeq = info.writeSeq
        if (first) recordsAtStart = with(OmiBytes) { info.unreadRecords.toLongClamped() }
        // Where to read from: where this sync left off if the pendant still holds it, else its
        // own read pointer.
        var start = info.readSeq
        val next = nextSeq
        val saved = savedFrontier
        if (next != null && next >= info.readSeq && next <= info.writeSeq) {
            start = next
        } else if (first && info.custody && saved != null &&
            saved.ringId == info.ringId &&
            saved.seq > info.readSeq && saved.seq <= info.writeSeq
        ) {
            // A custody pendant can still hold records this phone already made durable before an
            // app kill: skip them, and re-send their ADVANCE before reading on (contract §2) —
            // same ring only (§1c).
            recordsAtStart = with(OmiBytes) { (info.writeSeq - saved.seq).toLongClamped() }
            nextSeq = saved.seq
            advance(saved.seq, thenRead = true)
            return
        }
        nextSeq = start
        if (start >= endSeq) {
            phase = PendantSyncPhase.Finished
            return
        }
        readWindow()
    }

    private fun readWindow() {
        val start = nextSeq ?: return
        if (start >= endSeq) {
            askInfoAgainOrFinish()
            return
        }
        val count = minOf(OmiStorage.WINDOW_RECORDS.toULong(), endSeq - start).toLong()
        if (room().toLong() < count * OmiStorage.QUEUE_BYTES_PER_RECORD) {
            stop(PendantSyncStopReason.QueueFull)
            return
        }
        windowStart = start
        windowCount = count
        windowReceived = 0
        beganOk = false
        transferOpen = true
        reassembler = OmiRecordReassembler()
        phase = PendantSyncPhase.Reading
        send(OmiStorage.readCommand(start, count))
    }

    private fun askInfoAgainOrFinish() {
        if (reasks >= MAX_REASKS) {
            phase = PendantSyncPhase.Finished
            return
        }
        reasks += 1
        phase = PendantSyncPhase.AskingInfo
        send(OmiStorage.infoCommand())
    }

    private fun takeReadBegin(start: ULong, count: Long) {
        if (phase != PendantSyncPhase.Reading || beganOk) return
        // The firmware may clamp the count to what it holds, never move the start (storage.c:465-475).
        if (start != windowStart || count > windowCount) {
            stop(PendantSyncStopReason.Inconsistent)
            return
        }
        beganOk = true
        windowCount = count
        // Bytes before this belonged to another transfer.
        reassembler = OmiRecordReassembler()
    }

    private fun takeData(bytes: ByteArray) {
        // Before READ_BEGIN, DATA is an older transfer's tail.
        if (phase != PendantSyncPhase.Reading || !beganOk) return
        val skippedBefore = reassembler.skippedBytes
        val raws = reassembler.append(bytes)
        skippedBytes += reassembler.skippedBytes - skippedBefore
        takeRecords(raws)
    }

    private fun takeRecords(raws: List<ByteArray>) {
        for (raw in raws) {
            val record = OmiRingRecord.parse(raw) ?: continue
            windowReceived += 1
            recordsDone += 1
            take(record)
        }
    }

    private fun take(record: OmiRingRecord) {
        val fallbackBase = now()
        val consumed = (windowStart + windowReceived.toULong()).toLong()
        val remaining = maxOf(0L, endSeq.toLong() - consumed).toDouble()
        val placed = timeline.place(record, latest = fallbackBase) {
            // Only without a single trustworthy stamp before it: "now minus what is still
            // unread", the vendor app's own estimate.
            fallbackBase - remaining * OmiStorage.ESTIMATED_SECONDS_PER_RECORD
        }
        if (placed.newRun) closeOpenChunk()
        if (record.frames.isEmpty()) return
        if (openFrames.isEmpty()) openStart = placed.startedAt
        openFrames.addAll(record.frames)
        secondsSynced += record.frames.size.toDouble() * OmiStorage.FRAME_SECONDS
        if (openFrames.size >= MAX_FRAMES_PER_CHUNK) closeOpenChunk()
    }

    private fun closeOpenChunk() {
        if (openFrames.isEmpty()) return
        ready.add(ChunkCutter.Chunk(openStart, openFrames))
        openFrames = ArrayList()
    }

    private fun takeDone(status: Int, next: ULong) {
        // A DONE before READ_BEGIN is an older transfer's end, not ours; the firmware always
        // sends READ_BEGIN first (storage.c:500-524), and a READ it refused comes back as an ACK.
        if (phase != PendantSyncPhase.Reading || !beganOk) return
        transferOpen = false
        // The bytes held back waiting for a successor will get none now.
        val skippedBefore = reassembler.skippedBytes
        val tail = reassembler.finish()
        skippedBytes += reassembler.skippedBytes - skippedBefore
        takeRecords(tail)
        if (status != OmiStorage.STATUS_OK) {
            stop(PendantSyncStopReason.Pendant(status))
            return
        }
        val expected = windowStart + windowReceived.toULong()
        if (next != expected || windowReceived != windowCount || reassembler.pendingBytes != 0) {
            stop(PendantSyncStopReason.Inconsistent)
            return
        }
        if (!persistInHand()) {
            stop(PendantSyncStopReason.PersistFailed, persisted = true)
            return
        }
        nextSeq = next
        if (windowReceived > 0) reasks = 0
        val info = lastInfo
        if (info != null && info.custody) {
            advance(next, thenRead = true)
        } else if (windowReceived > 0) {
            // Legacy: free the tail the firmware's own checkpoint missed (see the header). These
            // records are on disk now.
            legacyAdvance(next)
        } else {
            readWindow()
        }
    }

    private fun advance(seq: ULong, thenRead: Boolean) {
        val ringId = lastInfo?.ringId
        if (ringId == null) {
            stop(PendantSyncStopReason.Inconsistent)
            return
        }
        pendingAdvance = seq
        readAfterAdvance = thenRead
        legacyAdvancing = false
        phase = PendantSyncPhase.Advancing
        send(OmiStorage.advanceIdCommand(ringId, seq))
    }

    private fun legacyAdvance(seq: ULong) {
        pendingAdvance = seq
        readAfterAdvance = true
        legacyAdvancing = true
        phase = PendantSyncPhase.Advancing
        send(OmiStorage.advanceCommand(seq))
    }

    private fun takeAck(status: Int) {
        when (phase) {
            PendantSyncPhase.Advancing -> {
                val seq = pendingAdvance ?: return
                pendingAdvance = null
                if (legacyAdvancing) {
                    // Whatever it answered, nothing is at stake: 10 means its read pointer is
                    // already there, 9 a busy SD; the records stay and at worst are read again.
                    // Never a reason to stop.
                    if (status != OmiStorage.STATUS_OK) log("legacy ADVANCE($seq) answered $status")
                    readWindow()
                    return
                }
                val ringId = lastInfo?.ringId ?: return
                if (status != OmiStorage.STATUS_OK) {
                    stop(PendantSyncStopReason.Pendant(status))
                    return
                }
                onAdvanced(Frontier(ringId, seq))
                if (readAfterAdvance) readWindow() else phase = PendantSyncPhase.Finished
            }
            PendantSyncPhase.AskingInfo, PendantSyncPhase.Reading -> {
                // A 0 is the STOP that opened the sync being acknowledged (storage.c:661-664
                // answers at once); never a refusal.
                if (status == OmiStorage.STATUS_OK) return
                // Any other ACK here is the pendant refusing the INFO or the READ (storage.c:356,
                // 462-466, 715, 759): not ready, out of range.
                stop(PendantSyncStopReason.Pendant(status))
            }
            else -> Unit
        }
    }

    // -- Ending -------------------------------------------------------------------------------

    /** Writes everything parsed so far through `persist` (durably, by the store's contract). True when there was nothing or it all landed. */
    private fun persistInHand(): Boolean {
        closeOpenChunk()
        if (ready.isEmpty()) return true
        val chunks: List<ChunkCutter.Chunk> = ready
        ready = ArrayList()
        return persist(chunks)
    }

    private fun stop(reason: PendantSyncStopReason, persisted: Boolean = false) {
        if (transferOpen) {
            // A READ may still be streaming: stop it so it does not keep freeing records nobody
            // will receive.
            send(OmiStorage.stopCommand())
            transferOpen = false
        }
        // Whole records that arrived are real audio (and on fw 3.0.21 the pendant has already
        // let them go): keep them, whatever ended this — including the ones the cut was holding
        // back for a successor.
        if (phase == PendantSyncPhase.Reading) {
            val skippedBefore = reassembler.skippedBytes
            val tail = reassembler.finish()
            skippedBytes += reassembler.skippedBytes - skippedBefore
            takeRecords(tail)
        }
        if (!persisted) persistInHand()
        pendingAdvance = null
        phase = PendantSyncPhase.Stopped(reason)
    }

    private fun touch() {
        lastActivity = now()
    }

    companion object {
        /** No notification for this long while waiting = stalled (the firmware itself waits up to 5 s for the SD to mount, storage.c:114). */
        const val STALL_TIMEOUT = 15.0

        /** Frames per chunk handed to the store — the live bridge's size (~30 s). */
        internal const val MAX_FRAMES_PER_CHUNK = 1500

        /** INFO re-asks in a row without a record delivered in between — a guard against a pendant whose INFO and READ disagree forever. */
        private const val MAX_REASKS = 3
    }
}
