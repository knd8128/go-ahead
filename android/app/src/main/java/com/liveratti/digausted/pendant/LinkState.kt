package com.liveratti.digausted.pendant

import com.liveratti.digausted.R

import org.json.JSONArray
import org.json.JSONObject

/**
 * A week of the pendant's link on this phone — the link half of
 * the author's earlier iOS health record, with its refusal 2 made a type instead of a flag:
 *
 * ⚠️⚠️ **A link the USER closed is never a drop.** Turning «Usar el collar» off,
 * turning the phone's Bluetooth off, and a reconnect this bridge asked for
 * itself all arrive through the same `onConnectionStateChange` as walking out of
 * range. They are recorded — a gap nobody can explain is worse than one that
 * says «él lo apagó» — and never counted as a «caída». A health number that calls
 * the user's own switch a failure is a lying number.
 *
 * It never interprets and never travels: no tool reads it, nothing speaks from
 * it, and nothing here asks a model anything.
 */
class LinkLedger {
    enum class Cause {
        /** The radio: out of range, the pendant powered off, a supervision timeout. The only drop. */
        RADIO,
        /** «Usar el collar» off, or the service stopping on the user's word. */
        HIS_SWITCH,
        /** The user turned the phone's Bluetooth (or airplane mode) on/off. */
        BLUETOOTH_OFF,
        /** This bridge rebuilt the link itself. */
        OURS,
    }

    enum class Kind { UP, DOWN, FAILED }

    class Record(val at: Long, val kind: Kind, val cause: Cause?, val reason: String?)

    private val list = mutableListOf<Record>()
    val records: List<Record> get() = list.toList()

    /** Since pairing on this phone; survives the week's trim on purpose. */
    var dropsEver = 0
        private set

    fun up(at: Long) = record(Record(at, Kind.UP, null, null))

    fun down(at: Long, cause: Cause, reason: String?) =
        record(Record(at, Kind.DOWN, cause, reason?.take(MAX_REASON)))

    fun failed(at: Long, reason: String?) = record(Record(at, Kind.FAILED, null, reason?.take(MAX_REASON)))

    private fun record(r: Record) {
        // A clock that went backwards would unsort the series every reading
        // depends on: refused.
        if (list.isNotEmpty() && r.at < list.last().at) return
        list += r
        if (r.kind == Kind.DOWN && r.cause == Cause.RADIO) dropsEver += 1
        val floor = r.at - WINDOW_MS
        list.removeAll { it.at < floor }
        while (list.size > MAX_RECORDS) list.removeAt(0)
    }

    /** Drops in the week before [now], the user's own switch excluded. */
    fun drops(now: Long): Int =
        list.count { it.kind == Kind.DOWN && it.cause == Cause.RADIO && it.at >= now - WINDOW_MS && it.at <= now }

    /** The last up/down at or before [at], or null if nothing is known. */
    fun stateAt(at: Long): Record? = list.lastOrNull { it.at <= at && it.kind != Kind.FAILED }

    fun toJson(): String = JSONObject()
        .put("dropsEver", dropsEver)
        .put("records", JSONArray().also { a ->
            list.forEach { r ->
                a.put(JSONObject().put("at", r.at).put("kind", r.kind.name)
                    .put("cause", r.cause?.name ?: JSONObject.NULL).put("reason", r.reason ?: JSONObject.NULL))
            }
        })
        .toString()

    companion object {
        const val WINDOW_MS = 7L * 24 * 3600 * 1000
        const val MAX_RECORDS = 1000
        const val MAX_REASON = 120

        /**
         * Who closed the link. ⚠️ The GATT status is NOT an input: 8, 19, 22 and
         * 133 do not say who, and reading «19 = remote terminated» as «the user turned
         * the pendant off» would be a guess. Only what this bridge itself did —
         * its flags set before the cancel — makes a disconnect the user's.
         */
        fun classify(stopping: Boolean, relinking: Boolean, bluetoothOff: Boolean): Cause = when {
            stopping -> Cause.HIS_SWITCH
            bluetoothOff -> Cause.BLUETOOTH_OFF
            relinking -> Cause.OURS
            else -> Cause.RADIO
        }

        fun fromJson(raw: String?): LinkLedger {
            val ledger = LinkLedger()
            try {
                val o = JSONObject(raw ?: return ledger)
                val a = o.optJSONArray("records") ?: JSONArray()
                for (i in 0 until a.length()) {
                    val r = a.getJSONObject(i)
                    ledger.list += Record(
                        r.getLong("at"),
                        Kind.valueOf(r.getString("kind")),
                        if (r.isNull("cause")) null else Cause.valueOf(r.getString("cause")),
                        if (r.isNull("reason")) null else r.getString("reason"),
                    )
                }
                ledger.dropsEver = o.optInt("dropsEver", 0)
            } catch (_: Exception) {
                return LinkLedger()
            }
            return ledger
        }
    }
}

/**
 * The user's mute (phone side): a hold mutes for a cap, a second hold
 * unmutes, and the window is kept for a week so the stretch reads as the USER's.
 *
 * ⚠️⚠️ **A muted stretch is a declared absence, never a drop.** And there is no
 * «sin límite»: a cap is the consent, so an unknown cap is the default
 * hour, never forever. A relaunch neither drops nor extends a mute — [until] is
 * persisted and read back.
 *
 * What this pass builds is **layer 1** only: the phone stops
 * accepting (the audio subscription is dropped and in-flight notifications are
 * discarded). Layer 2 (mic gain 0 on the pendant) waits on measurement M1 and is
 * a pendant write this app does not make.
 */
class Mute {
    enum class EndedBy { TAP, CAP, SCREEN }

    class Window(val startedAt: Long, val capMinutes: Int, var endedAt: Long? = null, var endedBy: EndedBy? = null)

    private val list = mutableListOf<Window>()
    val windows: List<Window> get() = list.toList()

    /** When the live mute ends by itself; null when not muted. */
    var until: Long? = null
        private set

    fun isMuted(now: Long): Boolean = until?.let { now < it } ?: false

    /** The user's hold. Returns true when it MUTED, false when it unmuted. */
    fun hold(now: Long, capMinutes: Int): Boolean {
        expireIfDue(now)
        if (isMuted(now)) {
            end(now, EndedBy.TAP)
            return false
        }
        val cap = if (capMinutes in CAPS) capMinutes else DEFAULT_CAP
        until = now + cap * 60_000L
        list += Window(now, cap)
        trim(now)
        return true
    }

    /** «Volver a grabar» from the screen. Never a way to START a mute. */
    fun unmute(now: Long): Boolean {
        if (!isMuted(now)) return false
        end(now, EndedBy.SCREEN)
        return true
    }

    /** The cap came: returns [EndedBy.CAP] once, when it did. */
    fun expireIfDue(now: Long): EndedBy? {
        val end = until ?: return null
        if (now < end) return null
        list.lastOrNull { it.endedAt == null }?.let { it.endedAt = end; it.endedBy = EndedBy.CAP }
        until = null
        return EndedBy.CAP
    }

    /** Was [at] inside a window the user declared? */
    fun mutedAt(at: Long): Boolean = list.any { w ->
        val end = w.endedAt ?: until ?: Long.MAX_VALUE
        at >= w.startedAt && at < end
    }

    private fun end(now: Long, by: EndedBy) {
        list.lastOrNull { it.endedAt == null }?.let { it.endedAt = now; it.endedBy = by }
        until = null
    }

    private fun trim(now: Long) {
        list.removeAll { (it.endedAt ?: now) < now - LinkLedger.WINDOW_MS }
    }

    fun toJson(): String = JSONObject()
        .put("until", until ?: JSONObject.NULL)
        .put("windows", JSONArray().also { a ->
            list.forEach { w ->
                a.put(JSONObject().put("startedAt", w.startedAt).put("cap", w.capMinutes)
                    .put("endedAt", w.endedAt ?: JSONObject.NULL).put("endedBy", w.endedBy?.name ?: JSONObject.NULL))
            }
        })
        .toString()

    companion object {
        /** 15/30/60/120, default 60, never unlimited. */
        val CAPS = listOf(15, 30, 60, 120)
        const val DEFAULT_CAP = 60

        fun fromJson(raw: String?): Mute {
            val mute = Mute()
            try {
                val o = JSONObject(raw ?: return mute)
                mute.until = if (o.isNull("until")) null else o.getLong("until")
                val a = o.optJSONArray("windows") ?: JSONArray()
                for (i in 0 until a.length()) {
                    val w = a.getJSONObject(i)
                    mute.list += Window(
                        w.getLong("startedAt"), w.getInt("cap"),
                        if (w.isNull("endedAt")) null else w.getLong("endedAt"),
                        if (w.isNull("endedBy")) null else EndedBy.valueOf(w.getString("endedBy")),
                    )
                }
            } catch (_: Exception) {
                return Mute()
            }
            return mute
        }
    }
}

/**
 * Why a stretch has no audio, in the user's words — four absences, four sentences, the
 * plain-words discipline applied to gaps. A mute wins over the radio: a link that
 * drops DURING a mute is still a drop for the health week, but the silence at
 * that moment is the one the user declared.
 */
enum class Absence(val words: Int) {
    LINKED(R.string.absence_linked),
    MUTED(R.string.absence_muted),
    STOPPED(R.string.absence_stopped),
    DROPPED(R.string.absence_dropped);

    companion object {
        fun at(at: Long, ledger: LinkLedger, mute: Mute): Absence {
            if (mute.mutedAt(at)) return MUTED
            val state = ledger.stateAt(at) ?: return STOPPED
            return when {
                state.kind == LinkLedger.Kind.UP -> LINKED
                state.cause == LinkLedger.Cause.RADIO -> DROPPED
                else -> STOPPED
            }
        }
    }
}

/**
 * What each gesture does. The double tap cuts the chunk in hand and records a conversation end
 * in the store: Phase 2 transcribes per conversation, and this is the boundary given by hand.
 *
 * The single tap does nothing unless the user gives it a job in Settings (2026-12-06, asked
 * for by a user): it was held back until false taps could be counted, so it ships OFF and the
 * user who turns it on is the one who counts them.
 */
object ButtonPolicy {
    enum class Action { NOTHING, TOGGLE_MUTE, END_CONVERSATION, ASSISTANT, OPEN_SELF, OPEN_APP }

    /** The jobs a single tap can be given; opening this app or another one since 0.8.0. */
    enum class SingleTap { NOTHING, END_CONVERSATION, TOGGLE_MUTE, ASSISTANT, OPEN_SELF, OPEN_APP }

    fun action(event: OmiButton.Event, holdMutes: Boolean, singleTap: SingleTap = SingleTap.NOTHING): Action = when (event) {
        OmiButton.Event.RELEASE -> if (holdMutes) Action.TOGGLE_MUTE else Action.NOTHING
        OmiButton.Event.DOUBLE_TAP -> Action.END_CONVERSATION
        OmiButton.Event.SINGLE_TAP -> when (singleTap) {
            SingleTap.NOTHING -> Action.NOTHING
            SingleTap.END_CONVERSATION -> Action.END_CONVERSATION
            SingleTap.TOGGLE_MUTE -> Action.TOGGLE_MUTE
            SingleTap.ASSISTANT -> Action.ASSISTANT
            SingleTap.OPEN_SELF -> Action.OPEN_SELF
            SingleTap.OPEN_APP -> Action.OPEN_APP
        }
        else -> Action.NOTHING
    }
}

/**
 * The buzz that answers a gesture, so the user knows it was taken with the LED off (asked for
 * on 2026-12-06): a different pattern per action. Values are the pendant's haptic pulses
 * ([OmiSettings.pulse]); the phone plays the same pattern as milliseconds.
 */
object Feedback {
    enum class Kind { SINGLE, CONVERSATION_ENDED, MUTED, RESUMED, PAUSED_BY_SCHEDULE }

    /** Pulses of the pendant's motor (1 = 100 ms, 2 = 300 ms, 3 = 500 ms). */
    fun pulses(kind: Kind): List<Int> = when (kind) {
        Kind.SINGLE -> listOf(1)
        Kind.CONVERSATION_ENDED -> listOf(1, 1)
        Kind.MUTED -> listOf(3)
        Kind.RESUMED -> listOf(1, 1, 1)
        Kind.PAUSED_BY_SCHEDULE -> listOf(2)
    }

    fun millis(pulse: Int): Long = when (pulse) {
        2 -> 300L
        3 -> 500L
        else -> 100L
    }

    /** The gap between two pulses, long enough to feel them apart. */
    const val GAP_MS = 250L
}

/**
 * «Usar el collar en este teléfono» — OFF unless the user turns it on.
 *
 * ⚠️⚠️ The pendant streams to one phone at a time: the vendor's Omi app must not
 * stay paired, or it empties the pendant's offline memory into its cloud
 * (CLAUDE.md gotcha).
 */
object PendantSwitch {
    const val DEFAULT_ENABLED = false

    /**
     * Asked only when the user turns it on, never at launch. ⚠️ `BLUETOOTH_SCAN` is
     * declared `neverForLocation`, so no location permission is ever involved.
     */
    val PERMISSIONS = listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT")

    fun shouldRun(enabled: Boolean, granted: Boolean): Boolean = enabled && granted
}
