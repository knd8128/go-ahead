package com.liveratti.digausted

import java.io.File
import com.liveratti.digausted.pendant.Absence
import com.liveratti.digausted.pendant.ButtonPolicy
import com.liveratti.digausted.pendant.LinkLedger
import com.liveratti.digausted.pendant.Mute
import com.liveratti.digausted.pendant.OmiButton
import com.liveratti.digausted.pendant.PendantSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Link state, the user's mute and the user's button on the Android bridge.
 *
 * ⚠️⚠️ Two sentences of CLAUDE.md are what this file asserts, because they are
 * the ones a health number gets wrong first: **a link the USER closed is never a
 * drop**, and **a muted stretch is a declared absence, never a drop**.
 */
class PendantLinkTest {

    private val minute = 60_000L

    // -- a link the user closed is never a drop ------------------------------------------------

    @Test
    fun `the user's own switch is recorded and is never a drop`() {
        val l = LinkLedger()
        l.up(at = 0)
        l.down(at = 10 * minute, cause = LinkLedger.Cause.HIS_SWITCH, reason = "stopped on the phone")
        l.up(at = 20 * minute)
        l.down(at = 30 * minute, cause = LinkLedger.Cause.BLUETOOTH_OFF, reason = "Bluetooth apagado")
        l.up(at = 40 * minute)
        l.down(at = 50 * minute, cause = LinkLedger.Cause.OURS, reason = "reconexión nuestra")
        assertEquals(0, l.drops(now = 60 * minute))
        assertEquals(0, l.dropsEver)
        assertEquals("all three are recorded, with their names", 6, l.records.size)
    }

    @Test
    fun `a real drop counts in the week and forever`() {
        val l = LinkLedger()
        l.up(at = 0)
        l.down(at = minute, cause = LinkLedger.Cause.RADIO, reason = "GATT 8")
        assertEquals(1, l.drops(now = 2 * minute))
        assertEquals(1, l.dropsEver)
        // A week later the record leaves, the count since pairing stays.
        l.up(at = 8 * 24 * 60 * minute)
        assertEquals(0, l.drops(now = 8 * 24 * 60 * minute))
        assertEquals(1, l.dropsEver)
    }

    @Test
    fun `the GATT status of a disconnect is classified once, and only our own flags make it the user's`() {
        // Android reports 8 (supervision timeout), 19 (remote terminated), 22
        // (local host terminated), 133 (GATT_ERROR): none of them says WHO, so
        // the status is never an input — only what this bridge itself did is.
        assertEquals(LinkLedger.Cause.RADIO, LinkLedger.classify(stopping = false, relinking = false, bluetoothOff = false))
        assertEquals(LinkLedger.Cause.HIS_SWITCH, LinkLedger.classify(stopping = true, relinking = false, bluetoothOff = false))
        assertEquals(LinkLedger.Cause.OURS, LinkLedger.classify(stopping = false, relinking = true, bluetoothOff = false))
        assertEquals(LinkLedger.Cause.BLUETOOTH_OFF, LinkLedger.classify(stopping = false, relinking = false, bluetoothOff = true))
        // The user's switch wins over everything else that happens on the same edge.
        assertEquals(LinkLedger.Cause.HIS_SWITCH, LinkLedger.classify(stopping = true, relinking = true, bluetoothOff = true))
    }

    @Test
    fun `the ledger survives a relaunch and a clock that went backwards never unsorts it`() {
        val l = LinkLedger()
        l.up(at = 5 * minute)
        l.down(at = 6 * minute, cause = LinkLedger.Cause.RADIO, reason = "x".repeat(500))
        l.up(at = 1 * minute) // backwards: refused
        val back = LinkLedger.fromJson(l.toJson())
        assertEquals(2, back.records.size)
        assertEquals(1, back.dropsEver)
        assertEquals(120, back.records[1].reason!!.length)
    }

    // -- a muted stretch is a declared absence ------------------------------------------------

    @Test
    fun `a hold mutes for the cap, a second hold unmutes, and the window is kept`() {
        val m = Mute()
        assertFalse(m.isMuted(now = 0))
        m.hold(now = 0, capMinutes = 60)
        assertTrue(m.isMuted(now = 59 * minute))
        assertEquals(60 * minute, m.until)
        m.hold(now = 10 * minute, capMinutes = 60)
        assertFalse(m.isMuted(now = 11 * minute))
        val w = m.windows.single()
        assertEquals(0L, w.startedAt)
        assertEquals(10 * minute, w.endedAt)
        assertEquals(Mute.EndedBy.TAP, w.endedBy)
    }

    @Test
    fun `a mute expires at its cap and says it was the cap`() {
        val m = Mute()
        m.hold(now = 0, capMinutes = 15)
        assertNull(m.expireIfDue(now = 14 * minute))
        val ended = m.expireIfDue(now = 15 * minute)
        assertEquals(Mute.EndedBy.CAP, ended)
        assertFalse(m.isMuted(now = 15 * minute))
        assertEquals(15 * minute, m.windows.single().endedAt)
    }

    @Test
    fun `there is no unlimited mute, and an unknown cap is the default hour`() {
        assertEquals(listOf(15, 30, 60, 120), Mute.CAPS)
        assertEquals(60, Mute.DEFAULT_CAP)
        for (bad in listOf(0, -1, 7, 10_000, Int.MAX_VALUE)) {
            val m = Mute()
            m.hold(now = 0, capMinutes = bad)
            assertEquals("cap $bad", 60 * minute, m.until)
        }
    }

    @Test
    fun `a relaunch neither drops nor extends a mute`() {
        val m = Mute()
        m.hold(now = 0, capMinutes = 30)
        val back = Mute.fromJson(m.toJson())
        assertTrue(back.isMuted(now = 29 * minute))
        assertEquals(30 * minute, back.until)
    }

    @Test
    fun `windows older than a week leave`() {
        val m = Mute()
        m.hold(now = 0, capMinutes = 15)
        m.expireIfDue(now = 15 * minute)
        m.hold(now = 8 * 24 * 60 * minute, capMinutes = 15)
        assertEquals(1, m.windows.size)
    }

    @Test
    fun `a stretch with no audio says why, and a mute is never a drop`() {
        val l = LinkLedger()
        val m = Mute()
        l.up(at = 0)
        m.hold(now = 10 * minute, capMinutes = 60)
        // The radio drops DURING the mute: it is still a drop for the health week…
        l.down(at = 20 * minute, cause = LinkLedger.Cause.RADIO, reason = "GATT 8")
        assertEquals(1, l.drops(now = 30 * minute))
        // …but the absence of audio at that moment is the USER's declared one.
        assertEquals(Absence.MUTED, Absence.at(25 * minute, l, m))
        assertEquals(R.string.absence_muted, Absence.MUTED.words)
        m.hold(now = 40 * minute, capMinutes = 60)
        assertEquals(Absence.DROPPED, Absence.at(45 * minute, l, m))
        l.up(at = 50 * minute)
        assertEquals(Absence.LINKED, Absence.at(55 * minute, l, m))
        l.down(at = 60 * minute, cause = LinkLedger.Cause.HIS_SWITCH, reason = "stopped on the phone")
        assertEquals(Absence.STOPPED, Absence.at(65 * minute, l, m))
        // Four absences, four different words.
        assertEquals(4, Absence.values().map { it.words }.toSet().size)
    }

    // -- the button -------------------------------------------------------------------------------

    @Test
    fun `the gesture table is fixed, and the single tap does nothing by default`() {
        assertEquals(ButtonPolicy.Action.TOGGLE_MUTE, ButtonPolicy.action(OmiButton.Event.RELEASE, holdMutes = true))
        assertEquals(ButtonPolicy.Action.NOTHING, ButtonPolicy.action(OmiButton.Event.RELEASE, holdMutes = false))
        assertEquals(ButtonPolicy.Action.END_CONVERSATION, ButtonPolicy.action(OmiButton.Event.DOUBLE_TAP, holdMutes = true))
        // Off until the user gives it a job in Settings (2026-12-06).
        assertEquals(ButtonPolicy.Action.NOTHING, ButtonPolicy.action(OmiButton.Event.SINGLE_TAP, holdMutes = true))
        assertEquals(ButtonPolicy.Action.NOTHING, ButtonPolicy.action(OmiButton.Event.LONG_TAP, holdMutes = true))
        assertEquals(ButtonPolicy.Action.NOTHING, ButtonPolicy.action(OmiButton.Event.PRESS, holdMutes = true))
    }

    // -- it ships off ---------------------------------------------------------------------------

    @Test
    fun `the bridge ships off, and Bluetooth is asked for only when the user turns it on`() {
        assertFalse("two bridges at once would double-file the user's day", PendantSwitch.DEFAULT_ENABLED)
        assertEquals(
            listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT"),
            PendantSwitch.PERMISSIONS,
        )
        assertFalse(PendantSwitch.shouldRun(enabled = false, granted = true))
        assertFalse(PendantSwitch.shouldRun(enabled = true, granted = false))
        assertTrue(PendantSwitch.shouldRun(enabled = true, granted = true))
    }

    // -- source walls ---------------------------------------------------------------------------

    private fun code(file: File): String = file.readLines()
        .filterNot { val t = it.trimStart(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*") }
        .joinToString("\n")

    private val pendantSources: String by lazy {
        File("src/main/java/com/liveratti/digausted/pendant").listFiles()!!
            .filter { it.extension == "kt" }.joinToString("\n") { code(it) }
    }

    @Test
    fun `the bridge writes to the pendant only its subscriptions, the LED, the buzz and, with the switch on, the sync`() {
        // ADR 0005 (2026-12-06): one door for a characteristic write, and it refuses any
        // characteristic outside OmiSettings.WRITABLE. ADR 0006 (2026-12-13): the clock and the
        // storage control get through that door only while the user has the offline sync on.
        // Never the mic gain, never firmware.
        assertEquals(1, Regex("""writeCharacteristic\(""").findAll(pendantSources).count())
        assertTrue(
            pendantSources.contains(
                "if (c.uuid !in OmiSettings.WRITABLE && !(settings.offlineSync && c.uuid in OfflineSync.WRITABLE)) return",
            ),
        )
        assertTrue(pendantSources.contains("val WRITABLE: Set<UUID> = setOf(OmiStorage.TIME_WRITE, OmiStorage.CONTROL)"))
        assertTrue(pendantSources.contains("writeDescriptor("))
        for (word in listOf("19B10012", "MIC_GAIN")) {
            assertFalse("the bridge mentions $word", pendantSources.contains(word))
        }
        // The clock is written in one place, behind the user's switch.
        assertEquals(1, Regex("""timeSyncValue\(System""").findAll(pendantSources).count())
        assertTrue(pendantSources.contains("if (settings.offlineSync) prepareOffline(g)"))
    }

    @Test
    fun `there is no OTA, no DFU and no SMP door in this app at all`() {
        // The update from our own app is not authorised on any unit.
        for (word in listOf("8D53DC1D", "SMP", "Dfu", "DFU", "mcumgr", "McuMgr", "1D14D6EE")) {
            assertFalse("the bridge mentions $word", pendantSources.contains(word))
        }
    }

    @Test
    fun `the button never starts a turn and never speaks`() {
        for (word in listOf("askTyped", "user_message", "user_audio", "PushToTalk", "Player", "AudioTrack")) {
            assertFalse("the pendant code reaches $word", pendantSources.contains(word))
        }
    }

    @Test
    fun `the manifest asks for scan without location and declares the connected-device type`() {
        val manifest = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
            .replace(File("src/main/AndroidManifest.xml").readText(), "")
        assertTrue(manifest.contains("android.permission.BLUETOOTH_SCAN"))
        assertTrue(manifest.contains("neverForLocation"))
        assertTrue(manifest.contains("android.permission.BLUETOOTH_CONNECT"))
        assertTrue(manifest.contains("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE"))
        assertTrue(manifest.contains("android:foregroundServiceType=\"connectedDevice|location\""))
    }

    /**
     * ⚠️ Until 2026-12-02 this test also asserted that the manifest held no location permission
     * at all, which was the same thing as «the pendant's scan never drags location in». The user
     * then asked for the place a conversation started to be exported beside its audio, so the
     * permission exists — asked for only by that switch, and used by one file. What the scan must
     * never do is unchanged and is now checked where it can be: `neverForLocation` above, and no
     * location in the pendant's own code here.
     */
    @Test
    fun `the pendant's own code never asks where the phone is`() {
        for (file in File("src/main/java/com/liveratti/digausted/pendant").walkTopDown().filter { it.extension == "kt" }) {
            val code = file.readText()
            assertFalse("${file.name} must not use location", code.contains("android.location"))
            assertFalse("${file.name} must not use LocationManager", code.contains("LocationManager"))
        }
    }
}
