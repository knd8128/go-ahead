package com.liveratti.digausted

import com.liveratti.digausted.drive.DriveApi
import com.liveratti.digausted.drive.DriveError
import com.liveratti.digausted.drive.DriveLedger
import com.liveratti.digausted.drive.DrivePlan
import com.liveratti.digausted.drive.DriveSync
import com.liveratti.digausted.drive.Planned
import com.liveratti.digausted.pendant.ButtonPolicy
import com.liveratti.digausted.pendant.Feedback
import com.liveratti.digausted.pendant.OmiButton
import com.liveratti.digausted.pendant.OmiSettings
import com.liveratti.digausted.recording.AudioStore
import com.liveratti.digausted.transcription.Conversation
import com.liveratti.digausted.transcription.Conversations
import com.liveratti.digausted.transcription.PauseWindows
import com.liveratti.digausted.transcription.PcmSource
import com.liveratti.digausted.transcription.Segment
import com.liveratti.digausted.transcription.SpeechGate
import com.liveratti.digausted.transcription.SpeechMarks
import com.liveratti.digausted.transcription.TimeWindow
import com.liveratti.digausted.transcription.Untranscribed
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 0.7.0 (2026-12-06): the split by speech in bridge mode, the configurable gaps, the pause
 * schedules, the pendant's two writable settings, the single tap and the Drive marks.
 */
class ReleaseSevenTest {
    private val zone = ZoneId.of("America/Mexico_City")
    private val m = 60_000L
    private val t0 = LocalDateTime.of(2026, 12, 6, 9, 0).atZone(zone).toInstant().toEpochMilli()
    private fun tmp(): File = Files.createTempDirectory("seven").toFile()

    // -- the split by speech ------------------------------------------------------------------

    /** Ten minutes of pendant audio that never stops: 20 chunks of 30 s, no hole anywhere. */
    private val stream = (0 until 20).map { (t0 + it * 30_000L) to 30_000L }

    @Test
    fun `without marks a stream that never stops is one long piece, as before`() {
        val u = Conversations.untranscribed(stream, 0, emptyList(), splitMs = 1 * m)
        assertEquals(listOf(Untranscribed(t0, t0 + 10 * m)), u)
    }

    @Test
    fun `with marks silence ends a piece at the gap the user chose`() {
        val dir = tmp()
        // Speech at 0:10–1:00, then 3 min of silence, then speech at 4:00–5:00.
        for ((start, length) in stream) {
            val speech = listOf(t0 + 10_000 to t0 + 60_000, t0 + 4 * m to t0 + 5 * m)
                .filter { (a, b) -> a < start + length && b > start }
                .map { (a, b) -> maxOf(a, start) to minOf(b, start + length) }
            SpeechMarks.append(dir, start, start + length, speech)
        }
        val marks = SpeechMarks.read(dir)
        val oneMinute = Conversations.untranscribed(stream, 0, emptyList(), splitMs = 1 * m, marks = marks)
        // The pad never reaches into a chunk heard as silence.
        assertEquals(
            listOf(
                Untranscribed(t0 + 9_000, t0 + 60_000),
                Untranscribed(t0 + 4 * m, t0 + 5 * m),
            ),
            oneMinute,
        )
        // With 5 min the same silence is inside one conversation.
        assertEquals(1, Conversations.untranscribed(stream, 0, emptyList(), splitMs = 5 * m, marks = marks).size)
    }

    @Test
    fun `a chunk the gate has not heard yet counts whole, so nothing is dropped meanwhile`() {
        val dir = tmp()
        SpeechMarks.append(dir, t0, t0 + 30_000, emptyList()) // heard: silence
        val marks = SpeechMarks.read(dir)
        val u = Conversations.untranscribed(stream.take(2), 0, emptyList(), splitMs = m, marks = marks)
        assertEquals(listOf(Untranscribed(t0 + 30_000, t0 + 60_000)), u)
    }

    @Test
    fun `a chunk is heard through the gate and its cuts become epoch stretches`() {
        val gate = object : SpeechGate {
            var fed = 0
            var flushed = false
            override fun accept(samples: FloatArray) { fed += samples.size }
            override fun inSpeech() = false
            override fun flush() { flushed = true }
            private val cuts = ArrayDeque(listOf(SpeechGate.Cut(16_000, FloatArray(32_000))))
            override fun poll(): SpeechGate.Cut? = if (flushed) cuts.removeFirstOrNull() else null
            override fun release() {}
        }
        val pcm = PcmSource { FloatArray(30 * 16_000) }
        val heard = SpeechMarks.hear(AudioStore.Stored(File("x.ogg"), t0, 30_000), pcm, gate)
        assertEquals(listOf(t0 + 1_000 to t0 + 3_000), heard)
        assertEquals(30 * 16_000, gate.fed)
    }

    @Test
    fun `the conversation split follows the user's gap when transcribing too`() {
        val segs = listOf(Segment(t0, t0 + 5_000, "uno"), Segment(t0 + 5_000 + 90_000, t0 + 100_000, "dos"))
        assertEquals(2, Conversations.of(segs, emptyList(), splitMs = m).size)
        assertEquals(1, Conversations.of(segs, emptyList(), splitMs = 3 * m).size)
    }

    // -- the upload wait --------------------------------------------------------------------

    @Test
    fun `a bridge piece goes up once the split and the user's wait have passed`() {
        val chunk = AudioStore.Stored(File("unused.ogg"), t0, 60_000)
        val piece = listOf(Untranscribed(t0, t0 + 60_000))
        fun plan(now: Long) = DrivePlan.day("2026-12-06", emptyList(), piece, listOf(chunk), zone, now, transcribe = false, splitMs = m, waitMs = 2 * m)
        assertTrue("not yet closed", plan(t0 + 60_000 + 2 * m).isEmpty())
        assertEquals(1, plan(t0 + 60_000 + 3 * m).size)
    }

    @Test
    fun `a transcribed conversation waits the longer of the split and the upload wait`() {
        val c = Conversation(listOf(Segment(t0, t0 + 60_000, "hola")))
        assertFalse(DrivePlan.settled(c, null, emptyList(), t0 + 60_000 + 2 * m, splitMs = 3 * m, waitMs = 1 * m))
        assertTrue(DrivePlan.settled(c, null, emptyList(), t0 + 60_000 + 3 * m, splitMs = 3 * m, waitMs = 1 * m))
    }

    // -- the Drive marks ----------------------------------------------------------------------

    private class Failing : DriveApi {
        var fail = true
        private var n = 0
        override fun exists(id: String) = true
        override fun children(folder: String): Set<String> = emptySet()
        override fun createFolder(name: String, parent: String?) = "f${n++}"
        override fun create(name: String, parent: String, mime: String, file: File): String {
            if (fail) throw DriveError(500, "boom")
            return "id${n++}"
        }
        override fun update(id: String, mime: String, file: File) {}
        override fun account(): String? = null
    }

    @Test
    fun `a failed upload is marked until the same file goes up`() {
        val ledger = DriveLedger(File(tmp(), "ledger.json"))
        val drive = Failing()
        val p = Planned("2026-12-06", "2026-12-06_0900.ogg", "audio/ogg", "1") { it.writeText("x") }
        runCatching { DriveSync(drive, ledger, tmp()).run(listOf(p)) }
        assertTrue(ledger.hasFailed(p.key))
        assertNull(ledger.fileId(p.key))
        drive.fail = false
        DriveSync(drive, ledger, tmp()).run(listOf(p))
        assertFalse(ledger.hasFailed(p.key))
        assertTrue(ledger.fileId(p.key) != null)
    }

    @Test
    fun `a finished day is skipped by later runs, until the folder is renamed or cleared`() {
        val file = File(tmp(), "ledger.json")
        val ledger = DriveLedger(file)
        ledger.setDone("2026-12-01", "Go Ahead")
        assertTrue(DriveLedger(file).isDone("2026-12-01", "Go Ahead"))
        assertFalse("a renamed folder starts empty", DriveLedger(file).isDone("2026-12-01", "Audios"))
        ledger.clear()
        assertFalse(DriveLedger(file).isDone("2026-12-01", "Go Ahead"))
    }

    // -- pause schedules ---------------------------------------------------------------------

    @Test
    fun `a pause schedule covers its hours and says when it ends, across midnight too`() {
        val lunch = TimeWindow("Comida", 14 * 60, 15 * 60)
        val night = TimeWindow("Noche", 23 * 60, 7 * 60)
        val at = { h: Int, min: Int -> LocalDateTime.of(2026, 12, 6, h, min).atZone(zone).toInstant().toEpochMilli() }
        assertEquals(lunch, PauseWindows.active(listOf(lunch, night), at(14, 30), zone))
        assertNull(PauseWindows.active(listOf(lunch, night), at(15, 0), zone))
        assertEquals(at(15, 0), PauseWindows.endOf(listOf(lunch), at(14, 30), zone))
        assertEquals(night, PauseWindows.active(listOf(night), at(2, 0), zone))
        assertEquals(at(7, 0), PauseWindows.endOf(listOf(night), at(2, 0), zone))
        assertNull(PauseWindows.endOf(listOf(lunch), at(16, 0), zone))
    }

    // -- the pendant ---------------------------------------------------------------------------

    @Test
    fun `the single tap does nothing unless the user gives it a job`() {
        assertEquals(ButtonPolicy.Action.NOTHING, ButtonPolicy.action(OmiButton.Event.SINGLE_TAP, holdMutes = true))
        assertEquals(ButtonPolicy.Action.END_CONVERSATION, ButtonPolicy.action(OmiButton.Event.SINGLE_TAP, true, ButtonPolicy.SingleTap.END_CONVERSATION))
        assertEquals(ButtonPolicy.Action.TOGGLE_MUTE, ButtonPolicy.action(OmiButton.Event.SINGLE_TAP, true, ButtonPolicy.SingleTap.TOGGLE_MUTE))
        assertEquals(ButtonPolicy.Action.ASSISTANT, ButtonPolicy.action(OmiButton.Event.SINGLE_TAP, true, ButtonPolicy.SingleTap.ASSISTANT))
        // The other gestures keep their jobs whatever the single tap does.
        assertEquals(ButtonPolicy.Action.END_CONVERSATION, ButtonPolicy.action(OmiButton.Event.DOUBLE_TAP, true, ButtonPolicy.SingleTap.ASSISTANT))
    }

    @Test
    fun `the pendant's settings are one byte each, clamped as the firmware wants`() {
        assertArrayEquals(byteArrayOf(0), OmiSettings.led(-5))
        assertArrayEquals(byteArrayOf(100), OmiSettings.led(250))
        assertArrayEquals(byteArrayOf(10), OmiSettings.led(10))
        assertArrayEquals(byteArrayOf(3), OmiSettings.pulse(3))
        assertArrayEquals(byteArrayOf(1), OmiSettings.pulse(9))
        assertEquals(true, OmiSettings.charging(byteArrayOf(1)))
        assertEquals(false, OmiSettings.charging(byteArrayOf(0)))
        assertNull(OmiSettings.charging(byteArrayOf()))
        assertEquals(setOf(OmiSettings.LED_DIM, OmiSettings.HAPTIC), OmiSettings.WRITABLE)
    }

    @Test
    fun `every gesture answers with its own buzz`() {
        val patterns = Feedback.Kind.entries.map { Feedback.pulses(it) }
        assertEquals("no two actions feel the same", patterns.size, patterns.toSet().size)
        assertTrue(patterns.flatten().all { it in 1..3 })
    }
}
