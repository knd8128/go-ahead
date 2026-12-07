package com.liveratti.digausted.pendant

import com.liveratti.digausted.R

import java.util.UUID

/**
 * The Omi pendant's wire facts, in one place, for the Android bridge.
 *
 * Every value is the one the author's earlier iOS client used, which read them from
 * the public vendor firmware source and measured the codec on a real
 * unit (fw 3.0.21, 2026-10-21). ⚠️ Nothing here was measured on an Android radio:
 * the first evening with a real pendant is that measurement.
 */
object Omi {
    val AUDIO_SERVICE: UUID = UUID.fromString("19B10000-E8F2-537E-4F6C-D104768A1214")
    val AUDIO_DATA: UUID = UUID.fromString("19B10001-E8F2-537E-4F6C-D104768A1214")
    val CODEC: UUID = UUID.fromString("19B10002-E8F2-537E-4F6C-D104768A1214")

    /** Standard battery service / level (notifies on fw ≥ 1.5). */
    val BATTERY_SERVICE: UUID = sig(0x180F)
    val BATTERY_LEVEL: UUID = sig(0x2A19)

    /** The Client Characteristic Configuration descriptor: how a subscription is written. */
    val CCCD: UUID = sig(0x2902)

    /**
     * Opus with 320-sample (20 ms) frames — `CODEC_ID 21` in the firmware's
     * `config.h`. ⚠️ 20 is ALSO Opus, with 10 ms frames; accepting it would make
     * [FRAME_SECONDS] wrong, so it is refused like PCM.
     */
    const val OPUS_20MS = 21

    /** One frame is 20 ms: the clock every follow-on chunk's `started_at` advances by. */
    const val FRAME_SECONDS = 0.02

    /** Every audio notification opens with packet number (u16 LE) + fragment (u8). */
    const val HEADER_BYTES = 3

    /** The MTU asked for: the stock firmware negotiates up to 247 on nRF5340. */
    const val MTU = 247

    private fun sig(short: Int): UUID =
        UUID.fromString(String.format("%08x-0000-1000-8000-00805f9b34fb", short))
}

/** What the codec characteristic said, and whether audio may be subscribed. */
sealed class CodecVerdict {
    object Accepted : CodecVerdict()
    /** Why audio was refused; [message] is the user's sentence, [reason] the log line. */
    data class Refused(val why: Why, val codec: Int = -1) : CodecVerdict() {
        enum class Why { MISSING, EMPTY, OTHER }

        val message: Int
            get() = when (why) {
                Why.MISSING -> R.string.codec_missing
                Why.EMPTY -> R.string.codec_empty
                Why.OTHER -> R.string.codec_other
            }

        val reason: String
            get() = when (why) {
                Why.MISSING -> "no codec characteristic; cannot confirm Opus"
                Why.EMPTY -> "empty codec value; cannot confirm Opus"
                Why.OTHER -> "codec $codec; only Opus (${Omi.OPUS_20MS}) is accepted"
            }
    }

    companion object {
        /**
         * ⚠️ Never assume a codec: a missing or empty value could be an older
         * firmware defaulting to PCM, which this bridge does not speak. Stored
         * audio is the same encoder's output, so a refused codec refuses
         * everything.
         */
        fun of(value: ByteArray?): CodecVerdict {
            if (value == null) return Refused(Refused.Why.MISSING)
            if (value.isEmpty()) return Refused(Refused.Why.EMPTY)
            val codec = value[0].toInt() and 0xFF
            return if (codec == Omi.OPUS_20MS) Accepted
            else Refused(Refused.Why.OTHER, codec)
        }
    }
}

/**
 * The two settings this app may write to the pendant, and the one state it reads (ADR 0005,
 * 2026-12-06), read from the vendor firmware source at the version the users' pendants run
 * (`transport.c:174-206`, `haptic.c:35-82`). Neither is the firmware: both are values the stock
 * firmware already exposes, the same the vendor's own app writes.
 */
object OmiSettings {
    val SERVICE: UUID = UUID.fromString("19B10010-E8F2-537E-4F6C-D104768A1214")
    /** LED brightness, READ | WRITE, one byte 0–100 (firmware default 50). */
    val LED_DIM: UUID = UUID.fromString("19B10011-E8F2-537E-4F6C-D104768A1214")
    /** Charging, READ | NOTIFY, one byte 1/0. */
    val CHARGING: UUID = UUID.fromString("19B10013-E8F2-537E-4F6C-D104768A1214")
    /** Present only on builds with the haptic motor (the users' units have it). */
    val HAPTIC_SERVICE: UUID = UUID.fromString("CAB1AB95-2EA5-4F4D-BB56-874B72CFC984")
    /** WRITE, one byte: 1 → 100 ms, 2 → 300 ms, 3 → 500 ms. */
    val HAPTIC: UUID = UUID.fromString("CAB1AB96-2EA5-4F4D-BB56-874B72CFC984")

    /** Every characteristic the app may write; `PendantLinkTest` holds the bridge to this list. */
    val WRITABLE: Set<UUID> = setOf(LED_DIM, HAPTIC)

    /** Exactly one byte, 0–100: the firmware refuses any other length. */
    fun led(percent: Int): ByteArray = byteArrayOf(percent.coerceIn(0, 100).toByte())

    /** One pulse: 1, 2 or 3 (100, 300, 500 ms); anything else is the shortest. */
    fun pulse(level: Int): ByteArray = byteArrayOf(level.takeIf { it in 1..3 }?.toByte() ?: 1)

    /** The charging byte: 1 charging, 0 not, anything else unknown. */
    fun charging(value: ByteArray?): Boolean? = when (value?.firstOrNull()?.toInt()) {
        1 -> true
        0 -> false
        else -> null
    }
}

/**
 * The pendant's button (firmware `button.c`), mirrored from the author's earlier iOS client.
 *
 * ⚠️ The button is the user's finger, not a voice: nothing it does ever starts a turn or
 * speaks (a turn with no words has no user turn for the guard to anchor).
 */
object OmiButton {
    val SERVICE: UUID = UUID.fromString("23BA7924-0000-1000-7450-346EAC492E92")
    val EVENT: UUID = UUID.fromString("23BA7925-0000-1000-7450-346EAC492E92")

    enum class Event(val code: Int) {
        SINGLE_TAP(1),
        DOUBLE_TAP(2),
        /** Defined, never notified: a 3 s hold powers the pendant off. */
        LONG_TAP(3),
        /** Defined, never notified. */
        PRESS(4),
        /** Notified after a hold longer than a tap (0.3–3 s). */
        RELEASE(5),
    }

    /**
     * The notification is `int[2]`; the event is the FIRST int32, little-endian.
     * Anything shorter than 4 bytes or an undefined code is nothing — never a
     * guessed event.
     */
    fun decode(data: ByteArray): Event? {
        if (data.size < 4) return null
        val raw = (data[0].toLong() and 0xFF) or
            ((data[1].toLong() and 0xFF) shl 8) or
            ((data[2].toLong() and 0xFF) shl 16) or
            ((data[3].toLong() and 0xFF) shl 24)
        return Event.values().firstOrNull { it.code.toLong() == raw }
    }
}

/**
 * Reassembles GATT notifications into whole Opus frames — `PendantPacketAssembler`
 * line for line, so the two bridges count the same losses the same way.
 *
 * The u16 counter increments per notification (wrapping at 0xFFFF); fragment 0
 * opens a frame and its continuations count up. A frame is complete when the
 * next fragment 0 arrives; a forward jump in the counter is a loss that tears the
 * open frame; a backward one is a duplicate, counted apart and dropped. ⚠️ A gap
 * is **counted, never silently dropped**.
 */
class PacketAssembler {
    var framesCompleted = 0; private set
    var framesDropped = 0; private set
    var gapEvents = 0; private set
    var lostNotifications = 0; private set
    var reorderedNotifications = 0; private set
    var malformed = 0; private set

    private var expected: Int? = null
    private val pending = java.io.ByteArrayOutputStream()
    private var pendingOpen = false
    private var lastFragment = 0
    private var tailCounted = false

    fun ingest(notification: ByteArray): List<ByteArray> {
        if (notification.size < Omi.HEADER_BYTES) {
            malformed += 1
            return emptyList()
        }
        val packet = (notification[0].toInt() and 0xFF) or ((notification[1].toInt() and 0xFF) shl 8)
        val fragment = notification[2].toInt() and 0xFF

        val expectedNow = expected
        if (expectedNow != null && packet != expectedNow) {
            val delta = (packet - expectedNow) and 0xFFFF
            if (delta >= 0x8000) {
                reorderedNotifications += 1
                return emptyList()
            }
            gapEvents += 1
            lostNotifications += delta
            if (pendingOpen) {
                framesDropped += 1
                pending.reset()
                pendingOpen = false
                tailCounted = true
            } else {
                tailCounted = false
            }
        }
        expected = (packet + 1) and 0xFFFF

        val completed = mutableListOf<ByteArray>()
        if (fragment == 0) {
            if (pendingOpen) {
                completed += pending.toByteArray()
                framesCompleted += 1
            }
            pending.reset()
            pending.write(notification, Omi.HEADER_BYTES, notification.size - Omi.HEADER_BYTES)
            pendingOpen = true
            lastFragment = 0
            tailCounted = false
        } else if (pendingOpen && fragment == lastFragment + 1) {
            pending.write(notification, Omi.HEADER_BYTES, notification.size - Omi.HEADER_BYTES)
            lastFragment = fragment
        } else {
            if (pendingOpen) {
                framesDropped += 1
                pending.reset()
                pendingOpen = false
                tailCounted = true
            } else if (!tailCounted) {
                framesDropped += 1
                tailCounted = true
            }
        }
        return completed
    }

    /**
     * Forget the counter history WITHOUT zeroing the counters — after the user's mute:
     * the jump across a stretch the bridge did not listen to is not loss.
     */
    fun resync() {
        expected = null
        pending.reset()
        pendingOpen = false
        lastFragment = 0
        tailCounted = false
    }

    /** Close the frame still open — the link dropped or the bridge stopped. */
    fun flushPending(): ByteArray? {
        if (!pendingOpen || pending.size() == 0) {
            pendingOpen = false
            return null
        }
        pendingOpen = false
        framesCompleted += 1
        val frame = pending.toByteArray()
        pending.reset()
        return frame
    }
}

/**
 * Frames in hand → chunks for the store (as in the author's earlier iOS client).
 *
 * A chunk is stamped by the phone's clock when its first frame arrives, cut at
 * 1500 frames (~30 s), or by the tick once it is 30 s old — a stream that merely
 * pauses reaches neither, and audio left in RAM dies with the process. Even a
 * one-frame tail travels.
 */
class ChunkCutter {
    /** ~30 s of whole Opus frames before it is on disk. [startedAt] in seconds since the epoch. */
    class Chunk(val startedAt: Double, val packets: List<ByteArray>)

    private val frames = mutableListOf<ByteArray>()
    private var startedAt = 0.0

    val inHand: Int get() = frames.size

    fun append(frame: ByteArray, now: Double): Chunk? {
        if (frames.isEmpty()) startedAt = now
        frames += frame
        return if (frames.size >= MAX_FRAMES) cut() else null
    }

    fun cutIfStale(now: Double): Chunk? =
        if (frames.isNotEmpty() && now - startedAt >= MAX_AGE_S) cut() else null

    fun cut(): Chunk? {
        if (frames.isEmpty()) return null
        val chunk = Chunk(startedAt, frames.toList())
        frames.clear()
        return chunk
    }

    companion object {
        const val MAX_FRAMES = 1500
        const val MAX_AGE_S = 30.0
    }
}
